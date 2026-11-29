package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;
import org.springframework.stereotype.Component;

@Component
public class MigrationPreGateStep extends MigrationGateStepBase
{
	@Override protected String getStageLabel() { return "PRE"; }
	@Override protected BuildEventType getPassThroughEvent() { return BuildEventType.SD_PRE_BUILD_UPDATE; }
}
