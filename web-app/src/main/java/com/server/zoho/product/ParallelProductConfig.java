package com.server.zoho.product;

import java.util.Collections;
import java.util.List;

public class ParallelProductConfig
{
	private String product;
	private String serviceName;
	private List<String> skipWhenRegionIn = Collections.emptyList();

	public String getProduct() { return product; }
	public void setProduct(String product) { this.product = product; }

	public String getServiceName() { return serviceName; }
	public void setServiceName(String serviceName) { this.serviceName = serviceName; }

	public List<String> getSkipWhenRegionIn() { return skipWhenRegionIn; }
	public void setSkipWhenRegionIn(List<String> skipWhenRegionIn)
	{
		this.skipWhenRegionIn = skipWhenRegionIn != null ? skipWhenRegionIn : Collections.emptyList();
	}

	public boolean appliesForRegion(String region)
	{
		return !skipWhenRegionIn.contains(region);
	}
}
