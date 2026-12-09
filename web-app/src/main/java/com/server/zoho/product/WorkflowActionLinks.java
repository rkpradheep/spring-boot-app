package com.server.zoho.product;

import com.server.framework.common.AppProperties;

import org.apache.commons.lang3.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Link + mode helpers for the workflow-action static page. Centralises the
 * {@code cliq.button.use-invoke-function} check and the {@code app.public-url}
 * concatenation so gate steps don't have to repeat it.
 */
public final class WorkflowActionLinks
{
	private static final String PATH = "/zoho/workflow-action.html";
	private static final String MODE_FLAG = "cliq.button.use-invoke-function";
	private static final String BASE_URL_KEY = "app.public-url";

	private WorkflowActionLinks() { }

	public static boolean useInvokeFunction()
	{
		return AppProperties.getBooleanProperty(MODE_FLAG, true);
	}

	public static String resumeUrl(String workflowId, String expectedState, Map<String, String> extraParams)
	{
		Map<String, String> params = new LinkedHashMap<>();
		params.put("workflowId", workflowId);
		params.put("op", "resume");
		if(StringUtils.isNotBlank(expectedState))
		{
			params.put("expected_state", expectedState);
		}
		if(extraParams != null)
		{
			params.putAll(extraParams);
		}
		return buildUrl(params);
	}

	public static String retryUrl(String workflowId)
	{
		Map<String, String> params = new LinkedHashMap<>();
		params.put("workflowId", workflowId);
		params.put("op", "retry");
		return buildUrl(params);
	}

	private static String buildUrl(Map<String, String> params)
	{
		String base = AppProperties.getProperty(BASE_URL_KEY, "");
		StringBuilder sb = new StringBuilder(base).append(PATH).append("?");
		boolean first = true;
		for(Map.Entry<String, String> e : params.entrySet())
		{
			if(!first) sb.append("&");
			sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
				.append("=")
				.append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
			first = false;
		}
		return sb.toString();
	}
}
