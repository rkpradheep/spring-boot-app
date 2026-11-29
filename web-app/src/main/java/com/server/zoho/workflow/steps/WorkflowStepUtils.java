package com.server.zoho.workflow.steps;

import org.apache.commons.lang3.StringUtils;

import java.util.Map;

public final class WorkflowStepUtils
{
	private WorkflowStepUtils() {}

	public static String userAttribution(Map<String, Object> ctx)
	{
		String by = (String) ctx.get("last_initiated_by");
		return StringUtils.isNotBlank(by) ? "\n\nInitiated by: {@" + by + "}" : "";
	}
}
