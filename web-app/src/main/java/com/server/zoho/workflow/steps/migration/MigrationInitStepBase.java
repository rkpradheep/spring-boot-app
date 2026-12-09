package com.server.zoho.workflow.steps.migration;

import com.server.framework.common.AppContextHolder;
import com.server.framework.common.AppProperties;
import com.server.framework.common.CommonService;
import com.server.framework.http.HttpContext;
import com.server.framework.http.HttpResponse;
import com.server.framework.http.HttpService;
import com.server.framework.service.WorkflowService;
import com.server.framework.workflow.WorkflowEngine;
import com.server.framework.workflow.definition.WorkFlowCommonEventType;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.framework.workflow.model.WorkflowStatus;
import com.server.zoho.ProductConfig;
import com.server.zoho.ZohoService;
import com.server.zoho.product.CliqButtonBuilder;
import com.server.zoho.product.CliqButtonConfig;
import com.server.zoho.product.WorkflowActionLinks;
import com.server.zoho.product.ProductRegistry;
import com.server.zoho.product.SdConfig;
import com.server.zoho.workflow.steps.WorkflowStepUtils;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts an SD migration for a specific stage (CSEZ / LOCAL / PRE / SANDBOX / INZPAY) and polls
 * for ISU file-content availability. Each stage is a concrete subclass declaring its buildStage
 * and sibling-product stageKey statically — no ctx.buildStage magic.
 * <p>
 * First call → calls SD migration API, stores migrationBuildId, schedules next tick, returns null.
 * Later calls → fetches ISU content; once available, posts diff + Continue/Abort buttons, pauses
 * at the paired MIGRATION_POLL_&lt;stage&gt; state.
 */
public abstract class MigrationInitStepBase extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MigrationInitStepBase.class.getName());
	private static final int ISU_FETCH_MAX_ATTEMPTS = 6;

	@Autowired protected WorkflowService workflowService;
	@Autowired @Lazy protected WorkflowEngine workflowEngine;

	protected MigrationInitStepBase()
	{
		super();
		setName("Migration Init " + getStageLabel());
		setDescription("Calls SD migration API for " + getStageLabel() + "; polls for ISU content; posts Continue/Abort buttons");
		setType(StepType.ACTION);
		setTimeoutSeconds(0);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	/**
	 * Stage identifier passed to SD ("SEZ" / "CT" / "IN" / "SANDBOX" / "INZPAY"). Drives
	 * SdConfig.resolveProductName and RegionConfig.resolveDc.
	 */
	protected abstract String getBuildStage();

	/**
	 * Key used to look up a sibling product via parent's {@code behavior.stage_products}.
	 * Null means "use the server repo itself"; set to e.g. "SANDBOX" to route the SD call
	 * at a sibling product (tpap_server_sandbox).
	 */
	protected String getStageKey() { return null; }

	/**
	 * Human-readable label used in step name/description and Cliq messages.
	 */
	protected abstract String getStageLabel();

	/**
	 * Retry re-runs the SD migration API call from scratch: clear migrationBuildId and the
	 * ISU-fetch attempt counter so the step's next execution hits the initiate branch.
	 */
	@Override
	@SuppressWarnings("unchecked")
	public void onRetry(WorkflowInstance instance)
	{
		if(instance.getContext() instanceof Map)
		{
			Map<String, Object> ctx = (Map<String, Object>) instance.getContext();
			ctx.remove("migrationBuildId");
			ctx.remove("isuFetchAttempt");
		}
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
		String migrationBuildId = (String) ctx.get("migrationBuildId");


		return migrationBuildId == null ? initiate(instance, ctx) : pollForIsuContent(instance, ctx, migrationBuildId);
	}

	private WorkflowEvent initiate(WorkflowInstance instance, Map<String, Object> ctx)
	{
		String serverRepoName = (String) ctx.get("serverProductName");
		String milestoneVersion = instance.getVariable("milestoneVersion");
		Boolean isDestructiveChange = Boolean.TRUE.equals(ctx.get("isDestructiveChange"));
		String migrationLabel = (String) ctx.getOrDefault("migrationLabel", "");
		String buildStage = getBuildStage();

		try
		{
			String sdProductName = getSdProductName(serverRepoName);
			ProductConfig product = ProductRegistry.byRepoName(sdProductName);
			SdConfig sd = product.getSd();
			String sdMigrationUrl = sd.getMigrationUrl();
			String serviceName = sd.getServiceName();
			String productName = sd.resolveProductName(buildStage);
			String dc = product.getRegion().resolveDc(buildStage);

			JSONObject buildOptions = new JSONObject()
				.put("destructive_change", isDestructiveChange)
				.put("add_migration", false)
				.put("kill_query", false)
				.put("is_threads_configurable", false)
				.put("skip_migration_webhooks", false)
				.put("migration_list", false)
				.put("migration_class", "com.adventnet.sas.upgrade.isu.ISMDefaultUpgradeHandler")
				.put("number_of_threads", 0)
				.put("script_update_alone", false);

			JSONArray notifyTo = new JSONArray().put("pradheep.rkd@zohocorp.com");

			String branchName = com.server.zoho.workflow.model.ProductBuildOptions.fromContext(ctx, serverRepoName).getBranchName();
			String buildUrl = ZohoService.getBuildURLForMilestone(sdProductName, milestoneVersion, branchName);
			JSONObject payload = new JSONObject()
				.put("service_name", serviceName)
				.put("product_name", productName)
				.put("data_center", dc)
				.put("region", buildStage)
				.put("deployment_mode", "live")
				.put("build_stage", "production")
				.put("build_url", buildUrl)
				.put("build_options", buildOptions)
				.put("notify_to", notifyTo)
				.put("comment", migrationLabel)
				.put("is_grid_edited", false)
				.put("alternate_url", false)
				.put("ro_sync_disabled", 0)
				.put("mig_type", "0")
				.put("run_as", "")
				.put("migration_label", migrationLabel)
				.put("url_upload", false)
				.put("provision_type", "migration");

			HttpHeaders headers = new HttpHeaders();
			headers.set("Authorization", ZohoService.getSDAccessToken());
			headers.setContentType(MediaType.APPLICATION_JSON);
			HttpEntity<String> requestEntity = new HttpEntity<>(payload.toString(), headers);

			//TODO: Remove this check and migration product is added for INZPAY
			if(StringUtils.equals(serviceName, "ZPayTPAP") && StringUtils.equals(buildStage, "INZPAY"))
			{
				sdMigrationUrl = sdMigrationUrl.replace("ZPAYTPAP_MIGRATION", "ZPAYTPAP");
			}

			String sdResponse = AppContextHolder.getBean(RestTemplate.class).postForObject(sdMigrationUrl, requestEntity, String.class);
			LOGGER.info("SD migration init response (" + getStageLabel() + "): " + sdResponse);

			JSONObject responseJSON = new JSONObject(sdResponse);
			boolean ok = responseJSON.optString("code", "").equals("SUCCESS");
			String message = responseJSON.getString("message");

			String initiator = WorkflowStepUtils.userAttribution(ctx);
			String stageSuffix = " for " + getStageLabel();

			if(!ok)
			{
				String error = "Migration initiation failed" + stageSuffix + ": " + message;
				ZohoService.sendRetryBuildWorkflowMessage(ctx, error + initiator);
				return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", error));
			}

			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), ctx, "MASTER BUILD", "Migration initiated successfully" + stageSuffix + initiator);

			String buildId = responseJSON.getJSONArray("details").getJSONObject(0).get("build_id") + "";
			ctx.put("migrationBuildId", buildId);
			ctx.put("isuFetchAttempt", 0);
			workflowEngine.scheduleNextTick(instance.getReferenceID(), 60_000L);
			return null;
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Migration init error (" + getStageLabel() + ")", e);
			ZohoService.sendRetryBuildWorkflowMessage(ctx, "Migration init failed (" + getStageLabel() + "): " + e.getMessage());
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", e.getMessage()));
		}
	}

	private WorkflowEvent pollForIsuContent(WorkflowInstance instance, Map<String, Object> ctx, String buildId)
	{
		int attempt = ctx.get("isuFetchAttempt") != null ? (int) ctx.get("isuFetchAttempt") : 0;
		attempt++;
		ctx.put("isuFetchAttempt", attempt);

		try
		{
			String sdISUFileContentFetch = AppProperties.getProperty("zoho.sd.isu.filecontent.api.url");
			HttpContext httpContext = new HttpContext(sdISUFileContentFetch, "GET");
			httpContext.setHeader("Authorization", ZohoService.getSDAccessToken());
			httpContext.setParam("build_id", buildId);

			HttpResponse httpResponse = AppContextHolder.getBean(HttpService.class).makeNetworkCall(httpContext);
			JSONObject json = new JSONObject(httpResponse.getStringResponse());
			JSONArray fileData = json.optJSONArray("fileData");

			if(fileData != null && fileData.length() > 0)
			{
				String diff = fileData.getString(0);
				LOGGER.info("Fetched ISU content for build " + buildId + " (" + getStageLabel() + ")");
				String pollState = pauseAtMigrationPoll(instance);
				postIsuAndButtons(ctx, instance.getReferenceID(), buildId, diff, pollState);
				return null;
			}

			if(attempt >= ISU_FETCH_MAX_ATTEMPTS)
			{
				String error = "Failed to fetch DD-DIFF for build id: " + buildId + " (" + getStageLabel() + ")";
				ZohoService.sendRetryBuildWorkflowMessage(ctx, error);
				return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", error));
			}

			workflowEngine.scheduleNextTick(instance.getReferenceID(), 60_000L);
			return null;
		}
		catch(Exception e)
		{
			LOGGER.log(Level.WARNING, "ISU fetch attempt " + attempt + " failed (" + getStageLabel() + ")", e);
			workflowEngine.scheduleNextTick(instance.getReferenceID(), 60_000L);
			return null;
		}
	}

	private void postIsuAndButtons(Map<String, Object> ctx, String workflowRef, String buildId, String diff, String expectedState)
	{
		String messageID = (String) ctx.get("messageID");
		if(messageID == null)
			return;

		ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, "MASTER BUILD", "ISU File Content for build ID " + buildId + " (" + getStageLabel() + "):\n\n" + diff);

		CliqButtonConfig continueBtn = new CliqButtonConfig();
		continueBtn.setLabel("Continue");
		continueBtn.setKey("continuemigration");

		CliqButtonConfig abortBtn = new CliqButtonConfig();
		abortBtn.setLabel("Abort");
		abortBtn.setKey("abortmigration");

		List<CliqButtonConfig> buttons = List.of(continueBtn, abortBtn);
		String confirmation = "*" + getStageLabel() + " META DATA MIGRATION*" + WorkflowStepUtils.userAttribution(ctx) + "\n\n" + CliqButtonBuilder.markdown(buttons);

		JSONObject refs = WorkflowActionLinks.useInvokeFunction()
			? CliqButtonBuilder.references(buttons, b ->
				"Continue".equals(b.getLabel())
					? workflowRef + "?expected_state=" + expectedState + "&action=CONTINUE_MIGRATION"
					: workflowRef + "?expected_state=" + expectedState + "&action=ABORT_MIGRATION")
			: CliqButtonBuilder.referencesOpenUrl(buttons, b ->
				"Continue".equals(b.getLabel())
					? WorkflowActionLinks.resumeUrl(workflowRef, expectedState, java.util.Map.of("action", "CONTINUE_MIGRATION", "label", b.getLabel()))
					: WorkflowActionLinks.resumeUrl(workflowRef, expectedState, java.util.Map.of("action", "ABORT_MIGRATION", "label", b.getLabel())));
		ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, "MASTER BUILD", confirmation, refs);
	}

	/**
	 * Look up the paired MIGRATION_POLL_&lt;stage&gt; via the YAML CONTINUE_MIGRATION transition,
	 * pre-stage it, pause. Returns the pre-staged state name (stale-click guard embeds this).
	 */
	private String pauseAtMigrationPoll(WorkflowInstance instance)
	{
		String next = workflowEngine.resolveNextState(instance, "CONTINUE_MIGRATION");
		if(next != null)
			instance.setCurrentState(next);
		instance.setStatus(WorkflowStatus.PAUSED);
		workflowService.saveInstance(instance);
		return next != null ? next : instance.getCurrentState();
	}

	/**
	 * Mirrors SDBuildAndPollStepBase.getSdProductName: when getStageKey() is set, route the SD
	 * call at the parent's sibling product via {@code behavior.stage_products[stageKey]}.
	 */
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
