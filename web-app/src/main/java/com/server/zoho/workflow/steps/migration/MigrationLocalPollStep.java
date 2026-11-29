package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationLocalPollStep extends MigrationPollStepBase
{
	@Override protected String getBuildStage() { return "CT"; }
	@Override protected String getStageLabel() { return "LOCAL"; }
	@Override protected String getPostMigrationEvent() { return BuildEventType.SD_LOCAL_BUILD_UPDATE.getValue(); }
	@Override protected String getInitStateName() { return "MIGRATION_INIT_LOCAL"; }
}
