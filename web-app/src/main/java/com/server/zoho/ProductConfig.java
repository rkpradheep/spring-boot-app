package com.server.zoho;

import com.server.zoho.product.BehaviorConfig;
import com.server.zoho.product.CliqConfig;
import com.server.zoho.product.RegionConfig;
import com.server.zoho.product.SdConfig;

public class ProductConfig
{
	private final String id;
	private final String channel;
	private final String branch;
	private boolean isServerRepo;
	private String buildUrl;
	private int order;
	private String gitlabUrl;
	private String gitlabToken;
	private String parentProduct;
	private String gitlabIssueUrl;
	private String productName;
	private String patchBuildZipName;

	private SdConfig sd;
	private RegionConfig region;
	private CliqConfig cliq;
	private BehaviorConfig behavior;

	public ProductConfig(String productName, String id, String channel, String branch, boolean isServerRepo, String buildUrl, int order, String gitlabUrl, String gitlabToken, String parentProduct, String gitlabIssueUrl, String patchBuildZipName)
	{
		this.productName = productName;
		this.id = id;
		this.channel = channel;
		this.branch = branch;
		this.isServerRepo = isServerRepo;
		this.buildUrl = buildUrl;
		this.order = order;
		this.gitlabUrl = gitlabUrl;
		this.gitlabToken = gitlabToken;
		this.parentProduct = parentProduct;
		this.gitlabIssueUrl = gitlabIssueUrl;
		this.patchBuildZipName = patchBuildZipName;
	}

	public String getProductName()
	{
		return productName;
	}

	public String getId()
	{
		return id;
	}

	public String getChannel()
	{
		return channel;
	}

	public String getBranch()
	{
		return branch;
	}

	public boolean isServerRepo()
	{
		return isServerRepo;
	}

	public String getBuildUrl()
	{
		return buildUrl;
	}

	public int getOrder()
	{
		return order;
	}

	public String getGitlabUrl()
	{
		return gitlabUrl;
	}

	public String getGitlabToken()
	{
		return gitlabToken;
	}

	public String getParentProduct()
	{
		return parentProduct;
	}

	public String getGitlabIssueUrl()
	{
		return gitlabIssueUrl;
	}

	public String getPatchBuildZipName()
	{
		return patchBuildZipName;
	}

	public SdConfig getSd() { return sd; }
	public void setSd(SdConfig sd) { this.sd = sd; }

	public RegionConfig getRegion() { return region; }
	public void setRegion(RegionConfig region) { this.region = region; }

	public CliqConfig getCliq() { return cliq; }
	public void setCliq(CliqConfig cliq) { this.cliq = cliq; }

	public BehaviorConfig getBehavior() { return behavior; }
	public void setBehavior(BehaviorConfig behavior) { this.behavior = behavior; }
}
