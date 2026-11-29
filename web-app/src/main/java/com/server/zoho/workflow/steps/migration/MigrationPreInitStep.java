package com.server.zoho.workflow.steps.migration;

import org.springframework.stereotype.Component;

@Component
public class MigrationPreInitStep extends MigrationInitStepBase
{
	@Override protected String getBuildStage() { return "IN"; }
	@Override protected String getStageLabel() { return "PRE"; }
}
