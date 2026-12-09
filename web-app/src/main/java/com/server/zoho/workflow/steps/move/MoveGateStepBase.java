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

import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Move gate: posts a Cliq "Move to X" button, pre-stages the next state looked up from the YAML
 * via {@link WorkflowEngine#resolveNextState}, and pauses. The user's click calls `/resume` — the
 * engine then runs the pre-staged state. No self-loop transitions, no two-pass pattern, no sendSignal.
 */
public abstract class MoveGateStepBase extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MoveGateStepBase.class.getName());

	@Autowired protected WorkflowService workflowService;
	@Autowired @Lazy protected WorkflowEngine workflowEngine;

	protected MoveGateStepBase()
	{
		super();
		setName("Move Gate " + getStageLabel());
		setDescription("Pre-stages the next state via YAML lookup and pauses until the user clicks the move button");
		setType(StepType.DECISION);
		setTimeoutSeconds(30);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	/** "PRE" / "IN" / "SANDBOX" */
	protected abstract String getStageLabel();

	/** Event name used to look up the pre-stage target in the YAML transition table. */
	protected abstract String getApprovalEvent();

	protected abstract String getButtonLabel();

	@Override
	@SuppressWarnings("unchecked")
	public WorkflowEvent execute(WorkflowInstance instance)
	{
		String nextState = workflowEngine.resolveNextState(instance, getApprovalEvent());
		if(nextState == null)
		{
			LOGGER.warning("Move gate " + getStageLabel() + ": no YAML transition for event " + getApprovalEvent() + " from state " + instance.getCurrentState());
			return new WorkflowEvent(WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", "No YAML transition for " + getApprovalEvent()));
		}

		// Pre-stage first so the button payload can embed the state the engine will be at on resume.
		instance.setCurrentState(nextState);

		Map<String, Object> ctx = (Map<String, Object>) instance.getContext();
		String messageID = (String) ctx.get("messageID");
		if(messageID != null)
		{
			CliqButtonConfig button = new CliqButtonConfig();
			button.setLabel(getButtonLabel());
			button.setKey("resume");

			String msg = "*MOVE TO " + getStageLabel() + "*\n\n" + CliqButtonBuilder.markdown(List.of(button));
			JSONObject refs = WorkflowActionLinks.useInvokeFunction()
				? CliqButtonBuilder.references(List.of(button), b -> instance.getReferenceID() + "?expected_state=" + nextState)
				: CliqButtonBuilder.referencesOpenUrl(List.of(button), b -> WorkflowActionLinks.resumeUrl(instance.getReferenceID(), nextState, Map.of("label", b.getLabel())));
			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, "MASTER BUILD", msg, refs);
		}

		instance.setStatus(WorkflowStatus.PAUSED);
		instance.setLastUpdateTime(System.currentTimeMillis());
		workflowService.saveInstance(instance);
		LOGGER.info("Move gate " + getStageLabel() + " paused " + instance.getReferenceID() + "; next state staged = " + nextState);
		return null;
	}
}
