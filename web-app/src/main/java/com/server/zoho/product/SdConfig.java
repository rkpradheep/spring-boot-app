package com.server.zoho.product;

public class SdConfig
{
	private String serviceName;
	private String productName;
	private String migrationProductName;
	private String buildUpdateUrl;
	private String buildStatusUrl;
	private String schedulerUrl;
	private String migrationUrl;
	private String migrationStatusUrl;
	private String inMigrationStatusUrl;

	public String getServiceName() { return serviceName; }
	public void setServiceName(String serviceName) { this.serviceName = serviceName; }

	public String getProductName() { return productName; }
	public void setProductName(String productName) { this.productName = productName; }

	public String getMigrationProductName() { return migrationProductName; }
	public void setMigrationProductName(String migrationProductName) { this.migrationProductName = migrationProductName; }

	public String getBuildUpdateUrl() { return buildUpdateUrl; }
	public void setBuildUpdateUrl(String buildUpdateUrl) { this.buildUpdateUrl = buildUpdateUrl; }

	public String getBuildStatusUrl() { return buildStatusUrl; }
	public void setBuildStatusUrl(String buildStatusUrl) { this.buildStatusUrl = buildStatusUrl; }

	public String getSchedulerUrl() { return schedulerUrl; }
	public void setSchedulerUrl(String schedulerUrl) { this.schedulerUrl = schedulerUrl; }

	public String getMigrationUrl() { return migrationUrl; }
	public void setMigrationUrl(String migrationUrl) { this.migrationUrl = migrationUrl; }

	public String getMigrationStatusUrl() { return migrationStatusUrl; }
	public void setMigrationStatusUrl(String migrationStatusUrl) { this.migrationStatusUrl = migrationStatusUrl; }

	public String getInMigrationStatusUrl() { return inMigrationStatusUrl; }
	public void setInMigrationStatusUrl(String inMigrationStatusUrl) { this.inMigrationStatusUrl = inMigrationStatusUrl; }

	public String resolveProductName(String buildStage)
	{
		if("CT".equals(buildStage) || "SEZ".equals(buildStage) || "INZPAY".equals(buildStage))
		{
			return migrationProductName != null ? migrationProductName : productName;
		}
		return productName;
	}
}
