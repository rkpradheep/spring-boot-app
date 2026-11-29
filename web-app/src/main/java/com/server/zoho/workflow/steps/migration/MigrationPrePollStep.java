package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationPrePollStep extends MigrationPollStepBase
{
	@Override protected String getBuildStage() { return "IN"; }
	@Override protected String getStageLabel() { return "PRE"; }
	@Override protected String getPostMigrationEvent() { return BuildEventType.SD_PRE_BUILD_UPDATE.getValue(); }
	@Override protected String getInitStateName() { return "MIGRATION_INIT_PRE"; }
}
