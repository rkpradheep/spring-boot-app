package com.server.zoho.workflow.steps.move;

import org.springframework.stereotype.Component;

@Component
public class MoveToInGateStep extends MoveGateStepBase
{
	@Override protected String getStageLabel()    { return "IN"; }
	@Override protected String getApprovalEvent() { return "MOVE_TO_IN_APPROVED"; }
	@Override protected String getButtonLabel()   { return "Move To IN"; }
}
