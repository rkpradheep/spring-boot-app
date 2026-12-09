package com.server.zoho.workflow.steps.move;

import com.server.framework.common.CommonService;
import com.server.framework.service.WorkflowService;
import com.server.framework.workflow.WorkflowEngine;
import com.server.framework.workflow.definition.WorkFlowCommonEventType;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.framework.workflow.model.WorkflowStatus;
import com.server.zoho.ZohoService;
import com.server.zoho.product.CliqButtonBuilder;
import com.server.zoho.product.CliqButtonConfig;
import com.server.zoho.product.WorkflowActionLinks;
import com.server.zoho.workflow.steps.WorkflowStepUtils;

import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Payout-only: asks the user whether to run the CSEZ stage. Two choices → two-pass dispatch.
 *
 *   First pass:  post "Move To CSEZ" + "Skip CSEZ" buttons, pause.
 *   Second pass: ctx.action set by /resume →
 *     - MOVE_TO_CSEZ_APPROVED → emits MOVE_TO_CSEZ_APPROVED, YAML routes to MIGRATION_GATE_CSEZ.
 *     - SKIP_CSEZ             → emits SKIP_CSEZ,             YAML routes to SD_LOCAL_BUILD_UPDATE.
 */
@Component
public class MoveToCsezGateStep extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MoveToCsezGateStep.class.getName());

	@Autowired private WorkflowService workflowService;
	@Autowired @Lazy private WorkflowEngine workflowEngine;

	public MoveToCsezGateStep()
	{
		super();
		setName("Move Gate CSEZ");
		setDescription("Move the build to CSEZ or skip the CSEZ stage and go straight to LOCAL");
		setType(StepType.DECISION);
		setTimeoutSeconds(30);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	@Override
	@SuppressWarnings("unchecked")
	public WorkflowEvent execute(WorkflowInstance instance)
	{
		Map<String, Object> ctx = (Map<String, Object>) instance.getContext();

		// Second pass: user clicked a button, action was injected by /resume.
		String action = (String) ctx.remove("action");
		if(action != null)
		{
			LOGGER.info("Move-to-CSEZ gate resuming with action=" + action);
			if("SKIP_CSEZ".equals(action))
			{
				String messageID = (String) ctx.get("messageID");
				String serverRepoName = (String) ctx.get("serverProductName");
				String gitlabIssueID = (String) ctx.get("gitlabIssueID");
				ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, serverRepoName, gitlabIssueID, "MASTER BUILD", "CSEZ stage skipped" + WorkflowStepUtils.userAttribution(ctx));
			}
			String targetEvent = "SKIP_CSEZ".equals(action) ? "SKIP_CSEZ" : "MOVE_TO_CSEZ_APPROVED";
			final String emit = targetEvent;
			return new WorkflowEvent(() -> emit, Map.of("stage", "CSEZ"));
		}

		// First pass: post buttons and pause.
		String messageID = (String) ctx.get("messageID");
		if(messageID != null)
		{
			CliqButtonConfig move = new CliqButtonConfig();
			move.setLabel("Move To CSEZ");
			move.setKey("movetocsez");

			CliqButtonConfig skip = new CliqButtonConfig();
			skip.setLabel("Skip CSEZ");
			skip.setKey("skipcsez");

			List<CliqButtonConfig> buttons = List.of(move, skip);
			String expectedState = instance.getCurrentState();
			String msg = "*MOVE TO CSEZ*\n\n" + CliqButtonBuilder.markdown(buttons);
			JSONObject refs = WorkflowActionLinks.useInvokeFunction()
				? CliqButtonBuilder.references(buttons, b ->
					"movetocsez".equals(b.getKey())
						? instance.getReferenceID() + "?expected_state=" + expectedState + "&action=MOVE_TO_CSEZ_APPROVED"
						: instance.getReferenceID() + "?expected_state=" + expectedState + "&action=SKIP_CSEZ")
				: CliqButtonBuilder.referencesOpenUrl(buttons, b ->
					"movetocsez".equals(b.getKey())
						? WorkflowActionLinks.resumeUrl(instance.getReferenceID(), expectedState, Map.of("action", "MOVE_TO_CSEZ_APPROVED", "label", b.getLabel()))
						: WorkflowActionLinks.resumeUrl(instance.getReferenceID(), expectedState, Map.of("action", "SKIP_CSEZ", "label", b.getLabel())));
			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, "MASTER BUILD", msg, refs);
		}

		instance.setStatus(WorkflowStatus.PAUSED);
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		LOGGER.info("Move-to-CSEZ gate paused " + instance.getReferenceID() + " awaiting Move/Skip");
		return null;
	}

	@Override
	public String getFailureEventName()
	{
		return WorkFlowCommonEventType.WORKFLOW_FAILED.getValue();
	}
}
