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
 * Sandbox-specific move gate. Unlike Move-to-Pre / Move-to-IN which have a single "approve"
 * target, sandbox is skippable (TPAP can bypass sandbox and go straight to Pre). So this gate
 * uses two-pass dispatch (can't pre-stage a single state):
 *
 *   First pass:  post "Move To Sandbox" + "Skip Sandbox" buttons, pause.
 *   Second pass: ctx.action set by /resume →
 *     - MOVE_TO_SANDBOX_APPROVED → emit MOVE_TO_SANDBOX_APPROVED, YAML routes to SD_SANDBOX_UPLOAD.
 *     - SKIP_SANDBOX             → emit SKIP_SANDBOX,             YAML routes to MOVE_TO_PRE_GATE.
 */
@Component
public class MoveToSandboxGateStep extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MoveToSandboxGateStep.class.getName());

	@Autowired private WorkflowService workflowService;
	@Autowired @Lazy private WorkflowEngine workflowEngine;

	public MoveToSandboxGateStep()
	{
		super();
		setName("Move Gate SANDBOX");
		setDescription("Move the build to Sandbox or skip the sandbox stage entirely");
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
			LOGGER.info("Move-to-Sandbox gate resuming with action=" + action);
			if("SKIP_SANDBOX".equals(action))
			{
				String messageID = (String) ctx.get("messageID");
				String serverRepoName = (String) ctx.get("serverProductName");
				String gitlabIssueID = (String) ctx.get("gitlabIssueID");
				ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, serverRepoName, gitlabIssueID, "MASTER BUILD", "Sandbox stage skipped" + WorkflowStepUtils.userAttribution(ctx));
			}
			String targetEvent = "SKIP_SANDBOX".equals(action) ? "SKIP_SANDBOX" : "MOVE_TO_SANDBOX_APPROVED";
			final String emit = targetEvent;
			return new WorkflowEvent(() -> emit, Map.of("stage", "SANDBOX"));
		}

		// First pass: post buttons and pause.
		String messageID = (String) ctx.get("messageID");
		if(messageID != null)
		{
			CliqButtonConfig move = new CliqButtonConfig();
			move.setLabel("Move To Sandbox");
			move.setKey("movetosandbox");

			CliqButtonConfig skip = new CliqButtonConfig();
			skip.setLabel("Skip Sandbox");
			skip.setKey("skipsandbox");

			List<CliqButtonConfig> buttons = List.of(move, skip);
			String expectedState = instance.getCurrentState();
			String msg = "*MOVE TO SANDBOX*\n\n" + CliqButtonBuilder.markdown(buttons);
			JSONObject refs = WorkflowActionLinks.useInvokeFunction()
				? CliqButtonBuilder.references(buttons, b ->
					"movetosandbox".equals(b.getKey())
						? instance.getReferenceID() + "?expected_state=" + expectedState + "&action=MOVE_TO_SANDBOX_APPROVED"
						: instance.getReferenceID() + "?expected_state=" + expectedState + "&action=SKIP_SANDBOX")
				: CliqButtonBuilder.referencesOpenUrl(buttons, b ->
					"movetosandbox".equals(b.getKey())
						? WorkflowActionLinks.resumeUrl(instance.getReferenceID(), expectedState, Map.of("action", "MOVE_TO_SANDBOX_APPROVED", "label", b.getLabel()))
						: WorkflowActionLinks.resumeUrl(instance.getReferenceID(), expectedState, Map.of("action", "SKIP_SANDBOX", "label", b.getLabel())));
			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, "MASTER BUILD", msg, refs);
		}

		instance.setStatus(WorkflowStatus.PAUSED);
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		LOGGER.info("Move-to-Sandbox gate paused " + instance.getReferenceID() + " awaiting Move/Skip");
		return null;
	}

	@Override
	public String getFailureEventName()
	{
		return WorkFlowCommonEventType.WORKFLOW_FAILED.getValue();
	}
}
