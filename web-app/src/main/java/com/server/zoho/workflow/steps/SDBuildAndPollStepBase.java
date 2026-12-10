package com.server.zoho.workflow.steps;

import com.server.framework.common.CommonService;
import com.server.framework.service.WorkflowService;
import com.server.framework.workflow.WorkflowEngine;
import com.server.framework.workflow.definition.WorkFlowCommonEventType;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.zoho.IntegService;
import com.server.zoho.ProductConfig;
import com.server.zoho.ZohoService;
import com.server.zoho.product.ProductRegistry;
import com.server.zoho.service.BuildProductService;
import com.server.zoho.workflow.model.BuildEventType;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import java.util.logging.Logger;

/**
 * One step for an SD-managed stage (CSEZ / LOCAL / PRE / IN / SANDBOX). Uses the
 * BuildInProgressStep pattern: at each poll boundary it schedules its own next tick
 * via {@code workflowEngine.scheduleNextTick(...)} and returns null.
 * <p>
 * First call  → upload build, store sdBuildId in context, schedule next tick, return null.
 * Later calls → fetch SD status.
 * - "Completed" → clear sdBuildId, emit the subclass's success event.
 * - "Failed" / "killed" → emit WORKFLOW_FAILED.
 * - anything else → schedule next tick, return null.
 */
public abstract class SDBuildAndPollStepBase extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(SDBuildAndPollStepBase.class.getName());

	@Autowired protected BuildProductService buildProductService;
	@Autowired @Lazy protected WorkflowEngine workflowEngine;
	@Autowired protected WorkflowService workflowService;

	private static final long POLL_INTERVAL_MS = 60_000L;
	/** Suffix appended to the current state once the SD upload is accepted and we're polling. */
	public static final String IN_PROGRESS_SUFFIX = "_INPROGRESS";

	protected SDBuildAndPollStepBase()
	{
		super();
		setName("SD " + getRegionLabel() + " Build + Poll");
		setDescription("Uploads build to " + getRegionLabel() + " and polls until Completed/Failed");
		setType(StepType.ACTION);
		setTimeoutSeconds(0);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	@Override public String getFailureEventName()
	{
		return WorkFlowCommonEventType.WORKFLOW_FAILED.getValue();
	}

	// --------------- region-specific hooks ---------------

	/**
	 * "CSEZ" / "LOCAL" / "PRE" / "IN"
	 */
	protected abstract String getRegionLabel();

	/**
	 * Data-center code used for the upload call.
	 */
	protected abstract String getDc(ProductConfig product);

	/**
	 * SD region string used for the upload call.
	 */
	protected abstract String getSdRegion(ProductConfig product);

	/**
	 * Build stage ("production" or "pre").
	 */
	protected abstract String getBuildStage();

	/**
	 * Event emitted when the build completes successfully. Subclasses can use a product-config lookup for product-specific routing.
	 */
	protected abstract String getSuccessEvent(ProductConfig product);

	/**
	 * Optional stage key used to resolve a sibling product via the parent's
	 * {@code behavior.stage_products} map. Return null to use the user-selected product.
	 * Example: SDSandboxUploadStep returns "INZPAY"; tpap_server.behavior.stage_products[INZPAY]
	 * resolves to tpap_server_sandbox so the SD call hits ZPaySandbox.
	 */
	protected String getStageKey()
	{
		return null;
	}

	/**
	 * Which product drives the SD call. Reads the parent's {@code stage_products[getStageKey()]};
	 * falls back to the user-selected product when unset.
	 */
	protected String getSdProductName(String serverRepoName)
	{
		String stageKey = getStageKey();
		if(stageKey == null)
			return serverRepoName;
		ProductConfig parent = ProductRegistry.byRepoName(serverRepoName);
		if(parent == null || parent.getBehavior() == null)
			return serverRepoName;
		String sibling = parent.getBehavior().getStageProducts().get(stageKey);
		return sibling != null ? sibling : serverRepoName;
	}

	/**
	 * Optional: override to short-circuit (e.g. tpap pre-sleep logic). Return true to defer the upload by one poll cycle.
	 */
	protected boolean waitBeforeUpload(ProductConfig product)
	{
		return false;
	}

	/**
	 * Render a Throwable's stack trace as a String. Used instead of {@code LOGGER.log(level, msg, t)}
	 * which routes through the JUL→SLF4J→logback bridge and blows up when logback-classic is
	 * missing (NoClassDefFoundError: ch/qos/logback/classic/spi/ThrowableProxy).
	 */
	private static String stackTraceString(Throwable t)
	{
		if(t == null) return "";
		StringWriter sw = new StringWriter();
		t.printStackTrace(new PrintWriter(sw));
		return sw.toString();
	}

	/**
	 * Retry re-uploads from scratch: clear the stale sdBuildId so the step's next execution
	 * falls into the "initiate" branch and does a fresh SD upload. Current state stays the same.
	 */
	@Override @SuppressWarnings("unchecked") public void onRetry(WorkflowInstance instance)
	{
		if(instance.getContext() instanceof Map)
		{
			((Map<String, Object>) instance.getContext()).remove("sdBuildId");
		}
	}

	// --------------- main loop ---------------

	@Override @SuppressWarnings("unchecked") public WorkflowEvent execute(WorkflowInstance instance)
	{
		if(!workflowEngine.isStillRunnable(instance.getReferenceID()))
		{
			LOGGER.info("SD " + getRegionLabel() + " aborting: instance " + instance.getReferenceID() + " no longer runnable");
			return null;
		}

		Map<String, Object> ctx = (Map<String, Object>) instance.getContext();
		String sdBuildId = (String) ctx.get("sdBuildId");

		return sdBuildId == null ? initiate(instance, ctx) : poll(instance, ctx, sdBuildId);
	}

	private WorkflowEvent initiate(WorkflowInstance instance, Map<String, Object> ctx)
	{
		String serverRepoName = (String) ctx.get("serverProductName");
		String sdProductName = getSdProductName(serverRepoName);
		String milestoneVersion = instance.getVariable("milestoneVersion");
		Long monitorId = (Long) ctx.get("monitorId");
		Long productId = (Long) ctx.get("productId");
		String initiator = WorkflowStepUtils.userAttribution(ctx);
		String serviceName = "";

		try
		{
			ProductConfig product = ProductRegistry.byRepoName(sdProductName);

			if(waitBeforeUpload(product))
			{
				LOGGER.info("SD " + getRegionLabel() + ": deferring upload by one poll cycle for " + sdProductName);
				workflowEngine.scheduleNextTick(instance.getReferenceID(), POLL_INTERVAL_MS);
				return null;
			}

			String branchName = com.server.zoho.workflow.model.ProductBuildOptions.fromContext(ctx, serverRepoName).getBranchName();
			String response = ZohoService.uploadBuild(sdProductName, milestoneVersion, getDc(product), getSdRegion(product), getBuildStage(), null, false, null, branchName);
			LOGGER.info("SD " + getRegionLabel() + " upload response: " + response);

			JSONObject responseJson = new JSONObject(response);
			boolean ok = responseJson.optString("code", "").equals("SUCCESS");
			String message = responseJson.optString("message", "");

			if(!ok)
			{
				ZohoService.sendRetryBuildWorkflowMessage(ctx, "Build update to " + serviceName + " " + getRegionLabel() + " failed ( " + milestoneVersion + " ) : " + message + initiator);
				return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", "SD " + getRegionLabel() + " upload failed: " + message));
			}

			String sdBuildId = responseJson.getJSONArray("details").getJSONObject(0).get("build_id") + "";
			ctx.put("sdBuildId", sdBuildId);

			initiator = WorkflowStepUtils.userAttribution(ctx);
			serviceName = product.getSd().getServiceName();
			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), ctx, "MASTER BUILD", "Build update initiated for " + serviceName + " " + getRegionLabel() + " ( " + milestoneVersion + " )" + initiator);

			markBuildInitiated(productId);

			// Once the SD upload is accepted, flip to a distinct "_INPROGRESS" state so the UI cannot
			// mistake polling for an open gate. The matching YAML entry maps this suffixed state back
			// to the same step so poll() picks up from here. Idempotent if already suffixed (retry).
			String base = instance.getCurrentState();
			if(base != null && !base.endsWith(IN_PROGRESS_SUFFIX))
			{
				instance.setCurrentState(base + IN_PROGRESS_SUFFIX);
			}
			workflowService.saveInstance(instance);

			LOGGER.info("SD " + getRegionLabel() + " initiated for monitorId=" + monitorId + ", sdBuildId=" + sdBuildId + ", state=" + instance.getCurrentState());
			workflowEngine.scheduleNextTick(instance.getReferenceID(), POLL_INTERVAL_MS);
			return null;
		}
		catch(Exception e)
		{
			LOGGER.severe("SD " + getRegionLabel() + " upload error: " + stackTraceString(e));
			ZohoService.sendRetryBuildWorkflowMessage(ctx, "Build update to " + serviceName + getRegionLabel() + " failed ( " + milestoneVersion + " )" + initiator);
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", e.getMessage()));
		}
	}

	private WorkflowEvent poll(WorkflowInstance instance, Map<String, Object> ctx, String sdBuildId)
	{
		String serverRepoName = (String) ctx.get("serverProductName");
		String sdProductName = getSdProductName(serverRepoName);
		String messageID = (String) ctx.get("messageID");
		String gitlabIssueID = (String) ctx.get("gitlabIssueID");
		String sdServiceName = ProductRegistry.byRepoName(serverRepoName).getSd().getServiceName();

		JSONObject response;
		try
		{
			response = ZohoService.getSDBuildStatus(sdProductName, sdBuildId);
		}
		catch(Exception e)
		{
			LOGGER.severe("SD " + getRegionLabel() + " status fetch failed: " + stackTraceString(e));
			workflowEngine.scheduleNextTick(instance.getReferenceID(), POLL_INTERVAL_MS);
			return null;
		}

		String overallStatus = response.getString("overall_status");
		boolean isKilled = StringUtils.equalsIgnoreCase(overallStatus, "killed");
		String buildUrl = response.optString("url", "");
		String buildUrlMessage = StringUtils.isNotEmpty(buildUrl) ? "\n\nBuild URL : " + buildUrl : "";
		String buildOwnerEmail = IntegService.getTodayBuildOwnerEmail(serverRepoName);

		if(overallStatus.equalsIgnoreCase("Failed") || isKilled)
		{
			String msg = "Build update failed in " + sdServiceName + " " + getRegionLabel() + buildUrlMessage + (isKilled ? "\n\nReason: Build was aborted" : "");
			String mention = StringUtils.isNotEmpty(buildOwnerEmail) ? "\n\nPlease check {@" + buildOwnerEmail + "}" : "\n\nPlease check {@participants}";

			ZohoService.sendRetryBuildWorkflowMessage(ctx, msg + mention);
			ctx.remove("sdBuildId");
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", msg));
		}

		if(!overallStatus.equalsIgnoreCase("Completed"))
		{
			if(overallStatus.equalsIgnoreCase("Scheduled"))
			{
				try
				{
					ZohoService.markScheduledBuildAsReady(sdProductName, sdBuildId);
				}
				catch(Exception e)
				{
					LOGGER.warning("Failed to mark scheduled build as ready: " + stackTraceString(e));
				}
			}
			workflowEngine.scheduleNextTick(instance.getReferenceID(), POLL_INTERVAL_MS);
			return null;
		}

		// Completed.
		ctx.remove("sdBuildId");

		String successMessage = "Build deployed successfully in " + sdServiceName + " " + getRegionLabel() + buildUrlMessage + "\n\nPlease start the testing {@participants}";
		ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, serverRepoName, gitlabIssueID, "MASTER BUILD", successMessage);

		ProductConfig product = ProductRegistry.byRepoName(serverRepoName);
		String nextEvent = getSuccessEvent(product);
		return new WorkflowEvent(() -> nextEvent, Map.of("message", getRegionLabel() + " build completed"));
	}

	/**
	 * Called on successful upload initiation. Subclasses override to mark product state.
	 */
	protected void markBuildInitiated(Long productId)
	{
		// default: no-op
	}
}
