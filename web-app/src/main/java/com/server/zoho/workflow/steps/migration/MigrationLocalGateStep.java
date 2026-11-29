package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationLocalGateStep extends MigrationGateStepBase
{
	@Override protected String getStageLabel()
	{
		return "LOCAL";
	}

	@Override protected BuildEventType getPassThroughEvent()
	{
		return BuildEventType.SD_LOCAL_BUILD_UPDATE;
	}
}
