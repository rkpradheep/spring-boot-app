package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationSandboxGateStep extends MigrationGateStepBase
{
	@Override protected String getStageLabel()
	{
		return "SANDBOX";
	}

	@Override protected BuildEventType getPassThroughEvent()
	{
		return BuildEventType.MOVE_TO_SANDBOX_READY;
	}
}
