package com.server.zoho.product;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public class BehaviorConfig
{
	private List<ParallelProductConfig> parallelProducts = Collections.emptyList();
	private List<String> iastJarNotNeededRegions = Collections.emptyList();
	private List<String> compliancePayloadRegions = Collections.emptyList();
	private boolean skipLocalBuildUpdateSleep = false;
	private boolean preMilestoneSleepEnabled = false;
	private boolean hasBuildOwnerRotation = true;
	private String patchZipName;
	private String productGroup;
	private String workflowName;
	/** stage key → sibling product name used for the SD call at that stage (e.g. INZPAY → tpap_server_sandbox). */
	private Map<String, String> stageProducts = Collections.emptyMap();

	public List<ParallelProductConfig> getParallelProducts() { return parallelProducts; }
	public void setParallelProducts(List<ParallelProductConfig> parallelProducts)
	{
		this.parallelProducts = parallelProducts != null ? parallelProducts : Collections.emptyList();
	}

	public List<String> getIastJarNotNeededRegions() { return iastJarNotNeededRegions; }
	public void setIastJarNotNeededRegions(List<String> iastJarNotNeededRegions)
	{
		this.iastJarNotNeededRegions = iastJarNotNeededRegions != null ? iastJarNotNeededRegions : Collections.emptyList();
	}

	public List<String> getCompliancePayloadRegions() { return compliancePayloadRegions; }
	public void setCompliancePayloadRegions(List<String> compliancePayloadRegions)
	{
		this.compliancePayloadRegions = compliancePayloadRegions != null ? compliancePayloadRegions : Collections.emptyList();
	}

	public boolean isSkipLocalBuildUpdateSleep() { return skipLocalBuildUpdateSleep; }
	public void setSkipLocalBuildUpdateSleep(boolean skipLocalBuildUpdateSleep) { this.skipLocalBuildUpdateSleep = skipLocalBuildUpdateSleep; }

	public boolean isPreMilestoneSleepEnabled() { return preMilestoneSleepEnabled; }
	public void setPreMilestoneSleepEnabled(boolean preMilestoneSleepEnabled) { this.preMilestoneSleepEnabled = preMilestoneSleepEnabled; }

	public boolean isHasBuildOwnerRotation() { return hasBuildOwnerRotation; }
	public void setHasBuildOwnerRotation(boolean hasBuildOwnerRotation) { this.hasBuildOwnerRotation = hasBuildOwnerRotation; }

	public String getPatchZipName() { return patchZipName; }
	public void setPatchZipName(String patchZipName) { this.patchZipName = patchZipName; }

	public String getProductGroup() { return productGroup; }
	public void setProductGroup(String productGroup) { this.productGroup = productGroup; }

	public String getWorkflowName() { return workflowName; }
	public void setWorkflowName(String workflowName) { this.workflowName = workflowName; }

	public Map<String, String> getStageProducts() { return stageProducts; }
	public void setStageProducts(Map<String, String> stageProducts)
	{
		this.stageProducts = stageProducts != null ? stageProducts : Collections.emptyMap();
	}

	public boolean iastJarNeededFor(String region)
	{
		return !iastJarNotNeededRegions.contains(region);
	}

	public boolean compliancePayloadNeededFor(String region)
	{
		return compliancePayloadRegions.contains(region);
	}
}
