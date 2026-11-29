package com.server.zoho.workflow.steps;

import com.server.framework.workflow.definition.WorkFlowCommonEventType;
import com.server.zoho.ProductConfig;

import org.springframework.stereotype.Component;

@Component
public class SDINPayBuildUploadStep extends SDBuildAndPollStepBase
{
	@Override protected String getRegionLabel() { return "INZPAY"; }
	@Override protected String getDc(ProductConfig p) { return p.getRegion().getInZpayDc(); }
	@Override protected String getSdRegion(ProductConfig p) { return p.getRegion().getSdRegion(); }
	@Override protected String getBuildStage() { return "production"; }
	@Override protected String getSuccessEvent(ProductConfig p) { return WorkFlowCommonEventType.WORKFLOW_COMPLETED.getValue(); }
}
