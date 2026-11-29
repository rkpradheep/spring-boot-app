package com.server.zoho.workflow.steps.migration;

import org.springframework.stereotype.Component;

@Component
public class MigrationCsezInitStep extends MigrationInitStepBase
{
	@Override protected String getBuildStage() { return "SEZ"; }
	@Override protected String getStageLabel() { return "CSEZ"; }
}
