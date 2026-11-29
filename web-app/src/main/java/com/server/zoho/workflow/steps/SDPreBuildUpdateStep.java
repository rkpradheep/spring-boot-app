package com.server.zoho.workflow.steps;

import com.server.zoho.ProductConfig;
import com.server.zoho.service.BuildProductService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class SDPreBuildUpdateStep extends SDBuildAndPollStepBase
{
	@Autowired private BuildProductService builds;

	@Override protected String getRegionLabel() { return "PRE"; }
	@Override protected String getDc(ProductConfig p) { return p.getRegion().getInDc(); }
	@Override protected String getSdRegion(ProductConfig p) { return p.getRegion().getSdRegion(); }
	@Override protected String getBuildStage() { return "pre"; }
	@Override protected String getSuccessEvent(ProductConfig p) { return "SD_PRE_COMPLETED"; }

	@Override
	protected void markBuildInitiated(Long productId)
	{
		if(productId != null) builds.getById(productId).ifPresent(builds::markSDPreBuildUpdateFailed);
	}
}
