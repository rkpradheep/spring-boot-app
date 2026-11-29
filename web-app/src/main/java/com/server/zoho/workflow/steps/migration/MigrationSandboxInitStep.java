package com.server.zoho.workflow.steps.migration;

import org.springframework.stereotype.Component;

@Component
public class MigrationSandboxInitStep extends MigrationInitStepBase
{
	@Override protected String getBuildStage() { return "INZPAY"; }
	@Override protected String getStageKey() { return "INZPAY"; }
	@Override protected String getStageLabel() { return "SANDBOX INZPAY"; }
}
