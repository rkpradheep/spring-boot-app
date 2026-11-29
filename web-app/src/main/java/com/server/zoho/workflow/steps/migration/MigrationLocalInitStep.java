package com.server.zoho.workflow.steps.migration;

import org.springframework.stereotype.Component;

@Component
public class MigrationLocalInitStep extends MigrationInitStepBase
{
	@Override protected String getBuildStage() { return "CT"; }
	@Override protected String getStageLabel() { return "LOCAL"; }
}
