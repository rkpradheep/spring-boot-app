package com.server.zoho.workflow.model;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class ProductBuildOptions
{
	public static final String CONTEXT_KEY = "productOptions";

	private String branchName;
	private boolean enableChannelMapping;
	private String channelName;

	public String getBranchName() { return branchName; }
	public void setBranchName(String branchName) { this.branchName = branchName; }

	public boolean isEnableChannelMapping() { return enableChannelMapping; }
	public void setEnableChannelMapping(boolean enableChannelMapping) { this.enableChannelMapping = enableChannelMapping; }

	public String getChannelName() { return channelName; }
	public void setChannelName(String channelName) { this.channelName = channelName; }

	public Map<String, Object> toMap()
	{
		Map<String, Object> m = new HashMap<>();
		m.put("branchName", branchName);
		m.put("enableChannelMapping", enableChannelMapping);
		m.put("channelName", channelName);
		return m;
	}

	@SuppressWarnings("unchecked")
	public static ProductBuildOptions fromContext(Map<String, Object> context, String productName)
	{
		ProductBuildOptions o = new ProductBuildOptions();
		if(context == null) return o;
		Object raw = context.get(CONTEXT_KEY);
		if(!(raw instanceof Map)) return o;
		Object inner = ((Map<String, Object>) raw).get(productName);
		if(!(inner instanceof Map)) return o;
		Map<String, Object> map = (Map<String, Object>) inner;
		Object b = map.get("branchName");
		o.setBranchName(b != null ? b.toString() : null);
		o.setEnableChannelMapping(Boolean.TRUE.equals(map.get("enableChannelMapping")));
		Object cn = map.get("channelName");
		o.setChannelName(cn != null ? cn.toString() : null);
		return o;
	}
}
