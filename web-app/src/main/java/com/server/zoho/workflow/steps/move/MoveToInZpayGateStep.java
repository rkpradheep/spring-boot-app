package com.server.zoho.workflow.steps.move;

import org.springframework.stereotype.Component;

/**
 * TPAP's final stage is INZPAY, not IN. Uses the same approval event + wiring as
 * {@link MoveToInGateStep} — only the user-facing label differs.
 */
@Component
public class MoveToInZpayGateStep extends MoveGateStepBase
{
	@Override protected String getStageLabel()    { return "INZPAY"; }
	@Override protected String getApprovalEvent() { return "MOVE_TO_IN_APPROVED"; }
	@Override protected String getButtonLabel()   { return "Move To INZPAY"; }
}
