package com.server.zoho.product;

import java.util.Collections;
import java.util.List;

public class RegionConfig
{
	private String ctDc;
	private String sezDc;
	private String inDc;
	private String inZpayDc;
	private String sdRegion;
	private List<String> inRegionCodes = Collections.emptyList();

	public String getCtDc() { return ctDc; }
	public void setCtDc(String ctDc) { this.ctDc = ctDc; }

	public String getSezDc() { return sezDc; }
	public void setSezDc(String sezDc) { this.sezDc = sezDc; }

	public String getInDc() { return inDc; }
	public void setInDc(String inDc) { this.inDc = inDc; }

	public String getInZpayDc() { return inZpayDc; }
	public void setInZpayDc(String inZpayDc) { this.inZpayDc = inZpayDc; }

	public String getSdRegion() { return sdRegion; }
	public void setSdRegion(String sdRegion) { this.sdRegion = sdRegion; }

	public List<String> getInRegionCodes() { return inRegionCodes; }
	public void setInRegionCodes(List<String> inRegionCodes)
	{
		this.inRegionCodes = inRegionCodes != null ? inRegionCodes : Collections.emptyList();
	}

	public String resolveDc(String buildStage)
	{
		if("CT".equals(buildStage)) return ctDc;
		if("SEZ".equals(buildStage)) return sezDc;
		if("INZPAY".equals(buildStage)) return inZpayDc != null ? inZpayDc : ctDc;
		return inDc;
	}

	public boolean isInRegion(String regionCode)
	{
		return inRegionCodes.contains(regionCode);
	}
}
