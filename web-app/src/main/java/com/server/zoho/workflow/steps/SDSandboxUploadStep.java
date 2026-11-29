package com.server.zoho.workflow.steps;

import com.server.zoho.ProductConfig;

import org.springframework.stereotype.Component;

@Component
public class SDSandboxUploadStep extends SDBuildAndPollStepBase
{
	@Override protected String getRegionLabel()
	{
		return "INZPAY";
	}

	/**
	 * Stage key driving the sibling-product lookup. The parent product's
	 * {@code behavior.stage_products[INZPAY]} resolves to e.g. {@code tpap_server_sandbox}.
	 */
	@Override protected String getStageKey()
	{
		return "INZPAY";
	}

	@Override protected String getDc(ProductConfig p)
	{
		String inZpayDc = p.getRegion().getInZpayDc();
		return inZpayDc != null ? inZpayDc : p.getRegion().getCtDc();
	}

	@Override protected String getSdRegion(ProductConfig p)
	{
		return "INZPAY";
	}

	@Override protected String getBuildStage()
	{
		return "production";
	}

	@Override protected String getSuccessEvent(ProductConfig p)
	{
		return "SD_SANDBOX_COMPLETED";
	}
}
