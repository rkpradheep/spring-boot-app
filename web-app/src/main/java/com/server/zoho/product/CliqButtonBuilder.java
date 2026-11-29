package com.server.zoho.product;

import org.json.JSONObject;

import java.util.List;
import java.util.function.Function;

/**
 * Builds Cliq instant-button payloads. Every button bridges to {@link #RESUME_FUNCTION},
 * a single bot function that forwards the click to POST /instances/{workflowId}/resume.
 * Per-button variation is just the label plus the argument key/value — the action block
 * is identical across the app.
 *
 * Instant buttons must use {@code invoke.function} per Cliq docs; open.url POST isn't
 * supported. See https://www.zoho.com/cliq/help/restapi/v2/buttons/#instant-buttons
 */
public final class CliqButtonBuilder
{
	public static final String RESUME_FUNCTION = "resumebuildworkflow";

	private CliqButtonBuilder() { }

	public static JSONObject build(CliqButtonConfig cfg, String value)
	{
		return new JSONObject()
			.put("type", "button")
			.put("object", new JSONObject()
				.put("label", cfg.getLabel())
				.put("action", new JSONObject()
					.put("type", "invoke.function")
					.put("data", new JSONObject().put("name", RESUME_FUNCTION)))
				.put("arguments", new JSONObject()
					.put("key", cfg.getKey())
					.put("value", value)
					.put("type", "+")
				));
	}

	public static JSONObject references(List<CliqButtonConfig> buttons, Function<CliqButtonConfig, String> valueFn)
	{
		JSONObject refs = new JSONObject();
		int i = 1;
		for(CliqButtonConfig btn : buttons)
		{
			refs.put(String.valueOf(i++), build(btn, valueFn.apply(btn)));
		}
		return refs;
	}

	public static String markdown(List<CliqButtonConfig> buttons)
	{
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < buttons.size(); i++)
		{
			if(i > 0) sb.append(" ");
			sb.append("[").append(buttons.get(i).getLabel()).append("]($").append(i + 1).append(")");
		}
		return sb.toString();
	}
}
