package com.server.zoho.product;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public class CliqConfig
{
	public static final String STATE_LOCAL_MIGRATION_REQUIRED = "local_migration_required";
	public static final String STATE_LOCAL_READY             = "local_ready";
	public static final String STATE_NON_LOCAL_READY         = "non_local_ready";

	private Map<String, List<CliqButtonConfig>> buttons = Collections.emptyMap();

	public Map<String, List<CliqButtonConfig>> getButtons() { return buttons; }
	public void setButtons(Map<String, List<CliqButtonConfig>> buttons)
	{
		this.buttons = buttons != null ? buttons : Collections.emptyMap();
	}

	public List<CliqButtonConfig> buttonsFor(String state)
	{
		return buttons.getOrDefault(state, Collections.emptyList());
	}
}
