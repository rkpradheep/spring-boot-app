package com.server.zoho.product;

import org.json.JSONObject;

import java.util.List;
import java.util.function.Function;

/**
 * Builds Cliq button payloads for two modes:
 * - invoke.function — click fires a bot function which POSTs /resume (used when
 *   {@code cliq.button.use-invoke-function=true}).
 * - open.url — click opens workflow-action.html in the browser; the page itself POSTs
 *   the right endpoint. Used when direct Cliq → server calls are blocked.
 *
 * See https://www.zoho.com/cliq/help/restapi/v2/buttons/ for the two action shapes.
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

	public static JSONObject buildOpenUrl(CliqButtonConfig cfg, String url)
	{
		return new JSONObject()
			.put("type", "button")
			.put("object", new JSONObject()
				.put("label", cfg.getLabel())
				.put("action", new JSONObject()
					.put("type", "open.url")
					.put("data", new JSONObject().put("web", url))));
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

	public static JSONObject referencesOpenUrl(List<CliqButtonConfig> buttons, Function<CliqButtonConfig, String> urlFn)
	{
		JSONObject refs = new JSONObject();
		int i = 1;
		for(CliqButtonConfig btn : buttons)
		{
			refs.put(String.valueOf(i++), buildOpenUrl(btn, urlFn.apply(btn)));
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
