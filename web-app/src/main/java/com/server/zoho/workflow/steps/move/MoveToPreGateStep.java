package com.server.zoho.workflow.steps.move;

import org.springframework.stereotype.Component;

@Component
public class MoveToPreGateStep extends MoveGateStepBase
{
	@Override protected String getStageLabel()    { return "PRE"; }
	@Override protected String getApprovalEvent() { return "MOVE_TO_PRE_APPROVED"; }
	@Override protected String getButtonLabel()   { return "Move To Pre"; }
}
