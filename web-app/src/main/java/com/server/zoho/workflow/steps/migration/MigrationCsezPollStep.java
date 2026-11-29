package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationCsezPollStep extends MigrationPollStepBase
{
	@Override protected String getBuildStage() { return "SEZ"; }
	@Override protected String getStageLabel() { return "CSEZ"; }
	@Override protected String getPostMigrationEvent() { return BuildEventType.SD_CSEZ_BUILD_UPDATE.getValue(); }
	@Override protected String getInitStateName() { return "MIGRATION_INIT_CSEZ"; }
}
