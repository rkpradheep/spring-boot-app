package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;
import org.springframework.stereotype.Component;

@Component
public class MigrationCsezGateStep extends MigrationGateStepBase
{
	@Override protected String getStageLabel() { return "CSEZ"; }
	@Override protected BuildEventType getPassThroughEvent() { return BuildEventType.SD_CSEZ_BUILD_UPDATE; }
}
