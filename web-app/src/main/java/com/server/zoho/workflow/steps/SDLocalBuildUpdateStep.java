package com.server.zoho.workflow.steps;

import com.server.zoho.ProductConfig;
import com.server.zoho.service.BuildProductService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class SDLocalBuildUpdateStep extends SDBuildAndPollStepBase
{
	@Autowired private BuildProductService builds;

	@Override protected String getRegionLabel() { return "LOCAL"; }
	@Override protected String getDc(ProductConfig p) { return p.getRegion().getCtDc(); }
	@Override protected String getSdRegion(ProductConfig p) { return "CT"; }
	@Override protected String getBuildStage() { return "production"; }

	@Override protected String getSuccessEvent(ProductConfig p) { return "SD_LOCAL_COMPLETED"; }

	@Override
	protected void markBuildInitiated(Long productId)
	{
		if(productId != null)
		{
			builds.getById(productId).ifPresent(builds::markSDLocalBuildUpdateInitiated);
		}
	}
}
