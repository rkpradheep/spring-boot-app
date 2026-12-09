package com.server.zoho.workflow.steps.migration;

import com.server.framework.common.CommonService;
import com.server.framework.service.WorkflowService;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.framework.workflow.model.WorkflowStatus;
import com.server.zoho.ZohoService;
import com.server.zoho.entity.BuildProductEntity;
import com.server.zoho.product.CliqButtonBuilder;
import com.server.zoho.product.CliqButtonConfig;
import com.server.zoho.product.WorkflowActionLinks;
import com.server.zoho.service.BuildProductService;
import com.server.zoho.workflow.model.BuildEventType;
import com.server.zoho.workflow.steps.WorkflowStepUtils;

import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Per-stage migration gate. Two user choices → two-pass dispatch (can't pre-stage a single target):
 * <p>
 * First pass (ctx.action absent):
 * - migration not required → emit passthrough event, done.
 * - migration required → post "Initiate Migration" + "Skip Migration" buttons, pause.
 * Second pass (ctx.action set by /resume query param):
 * - action=INITIATE_MIGRATION → emit INITIATE_MIGRATION, YAML routes to MIGRATION_INIT.
 * - action=SKIP_MIGRATION    → emit the stage's passthrough event, YAML routes to SD step.
 */
public abstract class MigrationGateStepBase extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MigrationGateStepBase.class.getName());

	@Autowired protected BuildProductService buildProductService;
	@Autowired protected WorkflowService workflowService;

	protected MigrationGateStepBase()
	{
		super();
		setName("Migration Gate " + getStageLabel());
		setDescription("Initiate or skip migration for " + getStageLabel() + "; passes through if migration not required");
		setType(StepType.DECISION);
		setTimeoutSeconds(30);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	/**
	 * "CSEZ" / "LOCAL" / "PRE" / "SANDBOX"
	 */
	protected abstract String getStageLabel();

	/**
	 * The event this gate emits when it passes through (no migration path).
	 */
	protected abstract BuildEventType getPassThroughEvent();

	@Override
	@SuppressWarnings("unchecked")
	public WorkflowEvent execute(WorkflowInstance instance)
	{
		Map<String, Object> ctx = (Map<String, Object>) instance.getContext();

		// Second pass: user clicked a button, action was injected by /resume.
		String action = (String) ctx.remove("action");
		if(action != null)
		{
			LOGGER.info("Migration gate " + getStageLabel() + " resuming with action=" + action);
			if("INITIATE_MIGRATION".equals(action))
			{
				return new WorkflowEvent(BuildEventType.INITIATE_MIGRATION, Map.of("stage", getStageLabel()));
			}
			String messageID = (String) ctx.get("messageID");
			String serverRepoName = (String) ctx.get("serverProductName");
			String gitlabIssueID = (String) ctx.get("gitlabIssueID");
			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, serverRepoName, gitlabIssueID, "MASTER BUILD", "Migration skipped for " + getStageLabel() + WorkflowStepUtils.userAttribution(ctx));
			return new WorkflowEvent(getPassThroughEvent(), Map.of("stage", getStageLabel(), "skipped", true));
		}

		boolean isMigrationRequired = Boolean.TRUE.equals(ctx.get("isMigrationRequired"));
		if(!isMigrationRequired)
		{
			LOGGER.info("Migration gate " + getStageLabel() + " passthrough (no migration required)");
			return new WorkflowEvent(getPassThroughEvent(), Map.of("stage", getStageLabel()));
		}

		Long productId = (Long) ctx.get("productId");
		String productName = productId != null
			? buildProductService.getById(productId).map(BuildProductEntity::getProductName).orElse(null)
			: null;
		if(productName == null)
		{
			LOGGER.warning("Migration gate " + getStageLabel() + ": no productName; passing through");
			return new WorkflowEvent(getPassThroughEvent(), Map.of("stage", getStageLabel()));
		}

		String messageID = (String) ctx.get("messageID");
		if(messageID != null)
		{
			CliqButtonConfig initiate = new CliqButtonConfig();
			initiate.setLabel("Initiate Migration");
			initiate.setKey("initiate");

			CliqButtonConfig skip = new CliqButtonConfig();
			skip.setLabel("Skip Migration");
			skip.setKey("skip");

			List<CliqButtonConfig> buttons = List.of(initiate, skip);
			String expectedState = instance.getCurrentState();
			String msg = "*" + getStageLabel() + " MIGRATION*\n\n" + CliqButtonBuilder.markdown(buttons);
			JSONObject refs = WorkflowActionLinks.useInvokeFunction()
				? CliqButtonBuilder.references(buttons, b ->
					"initiate".equals(b.getKey())
						? instance.getReferenceID() + "?expected_state=" + expectedState + "&action=INITIATE_MIGRATION"
						: instance.getReferenceID() + "?expected_state=" + expectedState + "&action=SKIP_MIGRATION")
				: CliqButtonBuilder.referencesOpenUrl(buttons, b ->
					"initiate".equals(b.getKey())
						? WorkflowActionLinks.resumeUrl(instance.getReferenceID(), expectedState, Map.of("action", "INITIATE_MIGRATION", "label", b.getLabel()))
						: WorkflowActionLinks.resumeUrl(instance.getReferenceID(), expectedState, Map.of("action", "SKIP_MIGRATION", "label", b.getLabel())));
			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, "MASTER BUILD", msg, refs);
		}

		instance.setStatus(WorkflowStatus.PAUSED);
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		LOGGER.info("Migration gate " + getStageLabel() + " paused " + instance.getReferenceID() + " awaiting Initiate/Skip");
		return null;
	}

}
