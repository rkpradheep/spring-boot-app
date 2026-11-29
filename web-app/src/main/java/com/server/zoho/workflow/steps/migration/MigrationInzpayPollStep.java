package com.server.zoho.workflow.steps.migration;

import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

@Component
public class MigrationInzpayPollStep extends MigrationPollStepBase
{
	@Override protected String getBuildStage() { return "INZPAY"; }
	@Override protected String getStageLabel() { return "INZPAY"; }
	@Override protected String getPostMigrationEvent() { return BuildEventType.SD_IN_ZPAY_PRE_BUILD_UPLOAD.getValue(); }
	@Override protected String getInitStateName() { return "MIGRATION_INIT_INZPAY"; }
}
