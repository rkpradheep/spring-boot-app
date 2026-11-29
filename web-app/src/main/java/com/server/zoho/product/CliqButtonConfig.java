package com.server.zoho.product;

/**
 * Describes a Cliq button. Since every button in this app now bridges to POST /resume
 * via a single Cliq function ({@link CliqButtonBuilder#RESUME_FUNCTION}), only the label
 * and the argument key need to vary per button.
 */
public class CliqButtonConfig
{
	private String label;
	private String key;

	public String getLabel() { return label; }
	public void setLabel(String label) { this.label = label; }

	public String getKey() { return key; }
	public void setKey(String key) { this.key = key; }
}
