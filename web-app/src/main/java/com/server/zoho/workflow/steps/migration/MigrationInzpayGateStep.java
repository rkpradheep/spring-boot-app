package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationInzpayGateStep extends MigrationGateStepBase
{
	@Override protected String getStageLabel() { return "INZPAY"; }
	@Override protected BuildEventType getPassThroughEvent() { return BuildEventType.SD_IN_ZPAY_PRE_BUILD_UPLOAD; }
}
