package com.server.zoho.workflow.steps;

import com.server.zoho.ProductConfig;
import com.server.zoho.service.BuildProductService;
import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class SDCsezBuildUpdateStep extends SDBuildAndPollStepBase
{
	@Autowired private BuildProductService builds;

	@Override protected String getRegionLabel() { return "CSEZ"; }
	@Override protected String getDc(ProductConfig p) { return p.getRegion().getSezDc(); }
	@Override protected String getSdRegion(ProductConfig p) { return "SEZ"; }
	@Override protected String getBuildStage() { return "production"; }

	@Override protected String getSuccessEvent(ProductConfig p) { return "SD_CSEZ_COMPLETED"; }

	@Override
	protected void markBuildInitiated(Long productId)
	{
		if(productId != null) builds.getById(productId).ifPresent(builds::markSDCSEZBuildUpdateInitiated);
	}
}
