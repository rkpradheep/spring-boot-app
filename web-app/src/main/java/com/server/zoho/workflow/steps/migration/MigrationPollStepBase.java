package com.server.zoho.workflow.steps.migration;

import com.server.framework.common.AppContextHolder;
import com.server.framework.common.AppProperties;
import com.server.framework.common.CommonService;
import com.server.framework.http.HttpContext;
import com.server.framework.http.HttpResponse;
import com.server.framework.http.HttpService;
import com.server.framework.workflow.WorkflowEngine;
import com.server.framework.workflow.definition.WorkFlowCommonEventType;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.zoho.ProductConfig;
import com.server.zoho.ZohoService;
import com.server.zoho.product.ProductRegistry;
import com.server.zoho.workflow.steps.WorkflowStepUtils;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs the SD migration-confirm call once, then polls SD migration status until done. Each stage
 * is a concrete subclass declaring its buildStage + post-migration event + paired init state —
 * no ctx.buildStage / ctx.postMigrationEvent magic.
 */
public abstract class MigrationPollStepBase extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MigrationPollStepBase.class.getName());

	@Autowired @Lazy protected WorkflowEngine workflowEngine;

	protected MigrationPollStepBase()
	{
		super();
		setName("Migration Poll " + getStageLabel());
		setDescription("Confirms/aborts " + getStageLabel() + " migration and polls SD until the migration is done");
		setType(StepType.ACTION);
		setTimeoutSeconds(0);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	/** Stage identifier ("SEZ" / "CT" / "IN" / "SANDBOX" / "INZPAY"). Drives IN-vs-non-IN status endpoint. */
	protected abstract String getBuildStage();

	/** Human-readable label for logs and Cliq messages. */
	protected abstract String getStageLabel();

	/**
	 * Event emitted when the migration completes successfully. YAML routes this to the next
	 * SD step for the stage (e.g. SD_CSEZ_BUILD_UPDATE after MIGRATION_POLL_CSEZ).
	 */
	protected abstract String getPostMigrationEvent();

	/**
	 * Name of the paired init state, used by onRetry to rewind the migration cycle.
	 */
	protected abstract String getInitStateName();

	/**
	 * Mirrors {@link MigrationInitStepBase#getStageKey()}: when set, route SD poll calls at the
	 * parent's sibling product via {@code behavior.stage_products[stageKey]} (e.g. SANDBOX hits
	 * {@code tpap_server_sandbox} rather than the raw server repo).
	 */
	protected String getStageKey() { return null; }

	/**
	 * Retry at MIGRATION_POLL rewinds to the paired MIGRATION_INIT_&lt;stage&gt;.
	 * Clears the SD migration IDs and confirmation state so the init step issues a fresh call.
	 */
	@Override
	@SuppressWarnings("unchecked")
	public void onRetry(WorkflowInstance instance)
	{
		if(instance.getContext() instanceof Map)
		{
			Map<String, Object> ctx = (Map<String, Object>) instance.getContext();
			ctx.remove("migrationBuildId");
			ctx.remove("migrationConfirmed");
			ctx.remove("isuFetchAttempt");
			ctx.remove("action");
		}
		instance.setCurrentState(getInitStateName());
	}

	@Override
	@SuppressWarnings("unchecked")
	public WorkflowEvent execute(WorkflowInstance instance)
	{
		if(!workflowEngine.isStillRunnable(instance.getReferenceID()))
		{
			return null;
		}

		Map<String, Object> ctx = (Map<String, Object>) instance.getContext();
		Boolean confirmed = (Boolean) ctx.get("migrationConfirmed");
		String buildId = (String) ctx.get("migrationBuildId");

		if(buildId == null)
		{
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", "No migrationBuildId in context"));
		}

		if(!Boolean.TRUE.equals(confirmed))
		{
			return confirm(instance, ctx, buildId);
		}

		return poll(instance, ctx, buildId);
	}

	private WorkflowEvent confirm(WorkflowInstance instance, Map<String, Object> ctx, String buildId)
	{
		String action = (String) ctx.getOrDefault("action", "CONTINUE_MIGRATION");
		boolean isAbort = "ABORT_MIGRATION".equals(action);
		String serverRepoName = (String) ctx.get("serverProductName");
		String messageID = (String) ctx.get("messageID");
		String gitlabIssueID = (String) ctx.get("gitlabIssueID");

		String sdMigrationUrl = AppProperties.getProperty(isAbort ? "zoho.sd.isu.quit.migration.api.url" : "zoho.sd.isu.continue.migration.api.url");

		try
		{
			HttpContext hc = new HttpContext(sdMigrationUrl, "GET");
			hc.setHeader("Authorization", ZohoService.getSDAccessToken());
			hc.setParam("build_id", buildId);

			HttpResponse resp = AppContextHolder.getBean(HttpService.class).makeNetworkCall(hc);
			String body = resp.getStringResponse();
			LOGGER.info("SD migration confirm response (" + getStageLabel() + "): " + body);

			boolean ok;
			String message = "";
			try
			{
				JSONObject json = new JSONObject(body);
				ok = !json.getJSONObject("meta").getString("response").equals("failure");
				JSONArray data = json.optJSONArray("data");
				message = data != null ? data.getString(0) : "";
			}
			catch(Exception e)
			{
				ok = true;
			}

			String initiator = WorkflowStepUtils.userAttribution(ctx);
			String stageSuffix = " for " + getStageLabel();

			if(isAbort)
			{
				String abortMessage = (ok ? "Migration aborted successfully" : "Migration abort failed: " + message) + stageSuffix;
				ZohoService.sendRetryBuildWorkflowMessage(ctx, abortMessage + initiator);
				return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", ok ? "Migration aborted by user" : "Migration abort failed: " + message));
			}
			if(!ok)
			{
				String error = "Migration confirm failed" + stageSuffix + ": " + message;
				ZohoService.sendRetryBuildWorkflowMessage(ctx, error + initiator);
				return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", error));
			}

			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, serverRepoName, gitlabIssueID, "MASTER BUILD", "Migration confirmed successfully" + stageSuffix + initiator);
			ctx.put("migrationConfirmed", true);
			workflowEngine.scheduleNextTick(instance.getReferenceID(), 60_000L);
			return null;
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Migration confirm error (" + getStageLabel() + ")", e);
			ZohoService.sendRetryBuildWorkflowMessage(ctx, "Migration confirm error for " + getStageLabel() + ": " + e.getMessage());
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", e.getMessage()));
		}
	}

	private WorkflowEvent poll(WorkflowInstance instance, Map<String, Object> ctx, String buildId)
	{
		String serverRepoName = (String) ctx.get("serverProductName");
		String sdProductName = getSdProductName(serverRepoName);
		String messageID = (String) ctx.get("messageID");
		String gitlabIssueID = (String) ctx.get("gitlabIssueID");
		boolean isIN = "IN".equals(getBuildStage()) || "INZPAY".equals(getBuildStage());

		JSONObject response;
		try
		{
			response = ZohoService.getSDMigrationBuildStatus(sdProductName, buildId, isIN);
		}
		catch(Exception e)
		{
			LOGGER.log(Level.WARNING, "Migration status fetch failed (" + getStageLabel() + ")", e);
			workflowEngine.scheduleNextTick(instance.getReferenceID(), 60_000L);
			return null;
		}

		String overallStatus = response.getString("overall_status");
		boolean isKilled = StringUtils.equalsIgnoreCase(overallStatus, "killed");
		String url = response.optString("url", "");
		String urlMessage = StringUtils.isNotEmpty(url) ? "\n\nBuild URL : " + url : "";
		String stageSuffix = " for " + getStageLabel();

		if(overallStatus.equalsIgnoreCase("Failed") || isKilled)
		{
			String msg = "Migration failed" + stageSuffix + urlMessage + (isKilled ? "\n\nReason: Migration was aborted" : "");
			ZohoService.sendRetryBuildWorkflowMessage(ctx, msg);
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", msg));
		}

		if(!overallStatus.equalsIgnoreCase("Completed"))
		{
			workflowEngine.scheduleNextTick(instance.getReferenceID(), 60_000L);
			return null;
		}

		ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, serverRepoName, gitlabIssueID, "MASTER BUILD", "Migration completed successfully" + stageSuffix + urlMessage);

		clearMigrationCtx(ctx);
		final String eventToEmit = getPostMigrationEvent();
		return new WorkflowEvent(() -> eventToEmit, Map.of("message", "Migration completed for " + getStageLabel()));
	}

	private static void clearMigrationCtx(Map<String, Object> ctx)
	{
		ctx.remove("migrationBuildId");
		ctx.remove("migrationConfirmed");
		ctx.remove("action");
		ctx.remove("isuFetchAttempt");
	}

	private String getSdProductName(String serverRepoName)
	{
		String stageKey = getStageKey();
		if(stageKey == null) return serverRepoName;
		ProductConfig parent = ProductRegistry.byRepoName(serverRepoName);
		if(parent == null || parent.getBehavior() == null) return serverRepoName;
		String sibling = parent.getBehavior().getStageProducts().get(stageKey);
		return sibling != null ? sibling : serverRepoName;
	}

}
