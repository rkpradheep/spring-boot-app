package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationSandboxPollStep extends MigrationPollStepBase
{
	@Override protected String getBuildStage() { return "INZPAY"; }
	@Override protected String getStageKey() { return "INZPAY"; }
	@Override protected String getStageLabel() { return "SANDBOX INZPAY"; }
	@Override protected String getPostMigrationEvent() { return BuildEventType.MOVE_TO_SANDBOX_READY.getValue(); }
	@Override protected String getInitStateName() { return "MIGRATION_INIT_SANDBOX"; }
}
