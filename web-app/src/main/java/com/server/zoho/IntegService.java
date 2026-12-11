package com.server.zoho;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.server.framework.common.AppContextHolder;
import com.server.framework.common.AppProperties;
import com.server.framework.common.CommonService;
import com.server.framework.common.DateUtil;
import com.server.framework.error.AppException;
import com.server.framework.service.ConfigurationService;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.zoho.controller.BuildWorkflowController;
import com.server.zoho.entity.BuildMonitorEntity;
import com.server.zoho.service.BuildMonitorService;
import com.server.zoho.service.BuildProductService;
import com.server.zoho.entity.BuildProductEntity;
import com.server.framework.workflow.WorkflowEngine;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class IntegService
{

	private final RestTemplate restTemplate;
	private final ObjectMapper objectMapper;

	@Autowired
	BuildMonitorService buildMonitorService;

	@Autowired
	BuildProductService buildProductService;

	@Autowired
	ConfigurationService configurationService;

	@Lazy
	@Autowired
	WorkflowEngine workflowEngine;

	private static final java.util.logging.Logger LOGGER = java.util.logging.Logger.getLogger(IntegService.class.getName());

	public IntegService()
	{
		this.restTemplate = new RestTemplate();
		this.objectMapper = new ObjectMapper();
		this.objectMapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
	}

	public static Map<String, ProductConfig> getProductConfig()
	{
		return (Map<String, ProductConfig>) ZohoService.getMetaConfig("PRODUCT_CONFIGS");
	}

	public static ProductConfig getProductConfigForID(String productID)
	{
		Map<String, ProductConfig> productConfigMap = (Map<String, ProductConfig>) ZohoService.getMetaConfig("PRODUCT_CONFIGS");
		for(ProductConfig config : productConfigMap.values())
		{
			if(config.getId().equals(productID))
			{
				return config;
			}
		}

		return null;
	}

	public static ProductConfig getProductConfig(String productName)
	{
		return ((Map<String, ProductConfig>) ZohoService.getMetaConfig("PRODUCT_CONFIGS")).get(productName);
	}

	/**
	 * Picks the workflow for a monitor by looking at the behavior.workflow_name of any product in it.
	 * Non-server products don't have a workflow_name — the server product's wins. If no product in the
	 * monitor declares one (e.g. the user built only non-server products from the payout group), fall
	 * back to the payout workflow: the non-server milestone + channel-mapping path is identical across
	 * workflows, so the choice is cosmetic in that case.
	 */
	private String resolveWorkflowName(Long monitorId)
	{
		return buildProductService.getProductsForMonitor(monitorId).stream()
			.map(BuildProductEntity::getProductName)
			.map(IntegService::getProductConfig)
			.filter(java.util.Objects::nonNull)
			.map(ProductConfig::getBehavior)
			.filter(java.util.Objects::nonNull)
			.map(com.server.zoho.product.BehaviorConfig::getWorkflowName)
			.filter(StringUtils::isNotBlank)
			.findFirst()
			.orElse("BuildWorkflow__payout_server");
	}

	public static String getTodayBuildOwnerEmail(String serverRepoName)
	{
		ProductConfig product = getProductConfig(serverRepoName);
		if(product == null || product.getBehavior() == null || !product.getBehavior().isHasBuildOwnerRotation())
		{
			return null;
		}
		return ((Map<String, String>) ZohoService.getMetaConfig("BUILD_OWNERS")).get(DateUtil.getFormattedCurrentTime("EEEE").toUpperCase());
	}

	public BuildResponse scheduleBuilds(BuildWorkflowController.BuildWorkflowRequest request)
	{
		Set<String> productNames = request.getProductNames();

		if(productNames == null || productNames.isEmpty())
		{
			return new BuildResponse("Invalid request. No products specified");
		}

		List<String> invalidProducts = new ArrayList<>();
		for(String product : productNames)
		{
			if(Objects.isNull(getProductConfig(product)))
			{
				invalidProducts.add(product);
			}
		}

		if(!invalidProducts.isEmpty())
		{
			String supportedRepos = String.join(", ", getProductConfig().keySet());
			return new BuildResponse("Invalid repo names provided: " + String.join(", ", invalidProducts) + " Supported repo names : " + supportedRepos);
		}

		scheduleBuildWorkFlow(request);

		return new BuildResponse("Build workflow scheduled successfully for " + productNames.size() + " products");

	}

	public BuildResponse initiateBuild(String productName, boolean isPatchBuild, String branchName)
	{
		try
		{
			//Mock for testing
			//						BuildResponse buildResponse = new BuildResponse(true, "Build has been started successfully", 11894653L, "RUNNING");
			//						buildResponse.setProductId("4670");
			//						buildResponse.setBuildType("FULLBUILD");
			//						buildResponse.setCheckoutLabel("master");
			//						buildResponse.setUrl("https://build.zohocorp.com/zoho/payout_serve/webhost/master/Nov_08_2025");
			//						buildResponse.setBuildLogId(11894653L);
			//						if(true)
			//							return buildResponse;

			//Mock for testing server
			//						BuildResponse buildResponse = new BuildResponse(true, "Build has been started successfully", 11723376L, "RUNNING");
			//						buildResponse.setProductId("4670");
			//						buildResponse.setBuildType("FULLBUILD");
			//						buildResponse.setCheckoutLabel("master");
			//						buildResponse.setUrl("https://build.zohocorp.com/zoho/payout_server/webhost/master/Oct_16_2025_1/");
			//
			//						if(true)
			//							return buildResponse;

			Map<String, ProductConfig> productConfigMap = getProductConfig();
			if(!productConfigMap.containsKey(productName))
			{
				String supportedRepos = String.join(", ", productConfigMap.keySet());
				return new BuildResponse("Invalid repo name provided: " + productName +
					"\n\nSupported repo names : " + supportedRepos);
			}

			if(isPatchBuild)
			{
				return callPatchBuildApi(productName, branchName);
			}

			ProductConfig config = productConfigMap.get(productName);
			String productId = config.getId();
			String userNames = "pradheep.rkd";
			String resolvedBranch = StringUtils.isNotBlank(branchName) ? branchName : config.getBranch();

			BuildRequest buildRequest = createBuildRequest(resolvedBranch, productId, userNames);
			return callBuildApi(buildRequest);

		}
		catch(AppException e)
		{
			throw e;
		}
		catch(Exception e)
		{
			return new BuildResponse("Request failed. Please try again later. Error: " + e.getMessage());
		}
	}

	private void scheduleBuildWorkFlow(BuildWorkflowController.BuildWorkflowRequest request)
	{
		Map<String, Object> context = null;
		String message= null;
		try
		{
			Set<String> productNames = request.getProductNames();
			boolean isMigrationRequired = request.isMigrationRequired();
			BuildMonitorEntity monitor = buildMonitorService.createBuildMonitor(productNames);

			BuildProductEntity firstProduct = buildProductService.getNextPendingProduct(monitor.getId()).orElse(null);

			String dateString = DateUtil.getFormattedCurrentTime("'Master Build' dd MMMM yyyy").toUpperCase();
			message = dateString + " (" + monitor.getId() + ")";
			String messageID;
			String gitlabIssueID;
			List<String> qualifiedProducts = buildProductService.getProductsForMonitor(monitor.getId()).stream().map(BuildProductEntity::getProductName).collect(Collectors.toList());

			context = new HashMap<>()
			{
				{
					put("monitorId", monitor.getId());
					put("productId", firstProduct.getId());
					put("isMigrationRequired", isMigrationRequired);
					put("isDestructiveChange", request.isDestructiveChange());
					put("migrationLabel", request.getMigrationLabel());
				}
			};

			Map<String, Map<String, Object>> optionsForContext = new HashMap<>();
			for(Map.Entry<String, com.server.zoho.workflow.model.ProductBuildOptions> e : request.getProductOptions().entrySet())
			{
				optionsForContext.put(e.getKey(), e.getValue().toMap());
			}
			context.put(com.server.zoho.workflow.model.ProductBuildOptions.CONTEXT_KEY, optionsForContext);

			Optional<String> serverRepoOptional = qualifiedProducts.stream().filter(productName -> productName.endsWith("_server")).findFirst();
			if(serverRepoOptional.isPresent())
			{
				String previousBuildMilestone = null;
				String serverRepoName = serverRepoOptional.get();

				context.put("serverProductName", serverRepoName);

				// Resolve the effective branch for the server repo (per-build override, else product config default).
				com.server.zoho.workflow.model.ProductBuildOptions serverRepoOptions = request.getProductOptions().get(serverRepoName);
				String serverBranch = (serverRepoOptions != null && StringUtils.isNotBlank(serverRepoOptions.getBranchName()))
					? serverRepoOptions.getBranchName()
					: getProductConfig(serverRepoName).getBranch();
				boolean isMasterBranch = "master".equalsIgnoreCase(serverBranch);

				if(!isMasterBranch)
				{
					// Reframe the thread title + top-line text for non-master branch builds.
					dateString = DateUtil.getFormattedCurrentTime("'Branch Build (" + serverBranch + ")' dd MMMM yyyy").toUpperCase();
					message = dateString + " (" + monitor.getId() + ")";
				}

				String initiatorEmail = ZohoService.getCurrentUserEmail();
				String initiatorMessage = StringUtils.equals(initiatorEmail, "SCHEDULER") ? initiatorEmail : "{@" + initiatorEmail + "}";

				String metaMigrationMessage = "\n\nMeta Migration Required : " + (isMigrationRequired ? "Yes" : "No");
				if(isMigrationRequired)
				{
					metaMigrationMessage = metaMigrationMessage + "\nDestructive Changes Involved : " + (request.isDestructiveChange() ? "Yes" : "No") + "\nMigration Label : " + request.getMigrationLabel();
				}
				initiatorMessage = "\n\nInitiated By : " + initiatorMessage;

				String buildOwnerEmail = IntegService.getTodayBuildOwnerEmail(serverRepoName);
				String buildOwnerMessage = StringUtils.isNotEmpty(buildOwnerEmail) ? "\n\nBuild Owner : {@" + buildOwnerEmail + "}" : StringUtils.EMPTY;

				if(isMasterBranch)
				{
					String masterBuildKey = serverRepoName.concat("_").concat(dateString);
					context.put("masterBuildKey", masterBuildKey);

					Optional<String> masterBuildOptional = configurationService.getValue(masterBuildKey);
					if(masterBuildOptional.isPresent())
					{
						LOGGER.info("Master build already taken. key: " + masterBuildKey + " with ID: " + masterBuildOptional.get());
						Optional<WorkflowInstance> workflowInstanceOptional = workflowEngine.getInstance(masterBuildOptional.get());

						WorkflowInstance workflowInstance = workflowInstanceOptional.get();
						Map<String, Object> contextTemp = (Map<String, Object>) workflowInstance.getContext();
						messageID = contextTemp.get("messageID").toString();
						gitlabIssueID = contextTemp.get("gitlabIssueID").toString();

						context.put("messageID", messageID);
						context.put("gitlabIssueID", gitlabIssueID);

						ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, message, "BUGFIX BUILD" + metaMigrationMessage + initiatorMessage + "\n\n{@participants}");

						Optional<BuildProductEntity> buildProductEntityOptional = buildProductService.getProductsForMonitor(Long.valueOf(masterBuildOptional.get())).stream().filter(buildProductEntity -> StringUtils.equals(buildProductEntity.getProductName(), serverRepoName)).findFirst();
						if(buildProductEntityOptional.isPresent())
						{
							previousBuildMilestone = buildProductEntityOptional.get().getMilestoneVersion();
						}
					}
					else
					{
						String appName = "\n\nApp Name : " + (serverRepoOptional.get().equals("payout_server") ? "PAYOUT" : "TPAP");
						messageID = ZohoService.postMessageToChannel(CommonService.getDefaultChannelUrl(), message + appName + metaMigrationMessage + initiatorMessage + buildOwnerMessage + "\n\n{@participants}");
						context.put("messageID", messageID);

						gitlabIssueID = ZohoService.createIssue(serverRepoOptional.get(), message);
						if(StringUtils.isNotEmpty(gitlabIssueID))
						{
							context.put("gitlabIssueID", gitlabIssueID);
							ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), messageID, null, null, message, "[GITLAB ISSUE CREATED](https://zpaygit.csez.zohocorpin.com/zohopay/" + serverRepoOptional.get() + "/-/issues/" + gitlabIssueID + ")");
						}

						configurationService.setValue(masterBuildKey, monitor.getId().toString(), DateUtil.getCurrentTimeInMillis() + DateUtil.ONE_DAY_IN_MILLISECOND);
					}
				}
				else
				{
					// Branch build: always new monitor; reuse Cliq thread for same (server repo, branch, date).
					String branchDate = DateUtil.getFormattedCurrentTime("dd-MMM-yyyy").toUpperCase();
					String branchBuildKey = "branch_build_" + serverRepoName + "_" + branchDate;
					context.put("branchBuildKey", branchBuildKey);

					Optional<String> existingMessageId = configurationService.getValue(branchBuildKey);
					if(existingMessageId.isPresent())
					{
						messageID = existingMessageId.get();
						context.put("messageID", messageID);
						LOGGER.info("Branch build thread already exists. key: " + branchBuildKey + " messageID: " + messageID);
						ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, message, "ADDITIONAL BRANCH BUILD" + metaMigrationMessage + initiatorMessage + "\n\n{@participants}");
					}
					else
					{
						String appName = "\n\nApp Name : " + (serverRepoOptional.get().equals("payout_server") ? "PAYOUT" : "TPAP");
						messageID = ZohoService.postMessageToChannel(CommonService.getDefaultChannelUrl(), message + appName + metaMigrationMessage + initiatorMessage + "\n\n{@participants}");
						context.put("messageID", messageID);
						configurationService.setValue(branchBuildKey, messageID, DateUtil.getCurrentTimeInMillis() + DateUtil.ONE_DAY_IN_MILLISECOND);
						LOGGER.info("Branch build thread created. key: " + branchBuildKey + " messageID: " + messageID);
					}
					LOGGER.info("Skipping GitLab issue creation for non-master branch build (" + serverBranch + ")");
				}

				if(!isMasterBranch)
				{
					LOGGER.info("Skipping changeset generation for non-master branch build (" + serverBranch + ")");
				}
				else if(StringUtils.isNotEmpty(previousBuildMilestone))
				{
					String buildRUL = ZohoService.getBuildURLForMilestone(serverRepoName, previousBuildMilestone);
					JSONObject changesets = serverRepoOptional.get().equals("payout_server") ? ZohoService.generatePayoutChangSetsForURL(buildRUL) : ZohoService.generateZPayTPAPChangSetsForURL(buildRUL);
					ZohoService.postChangeSet(changesets, CommonService.getDefaultChannelUrl(), context, false);
				}
				else
				{
					JSONObject changesets = serverRepoOptional.get().equals("payout_server") ? ZohoService.generatePayoutChangSetsFromIDC() : ZohoService.generateZPayTPAPChangSetsFromIDC();
					ZohoService.postChangeSet(changesets, CommonService.getDefaultChannelUrl(), context, true);
				}
			}

			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, message, "Products qualified for build : \n\n" + String.join("\n\n", qualifiedProducts));

			String referenceID = monitor.getId().toString();
			String workflowName = resolveWorkflowName(monitor.getId());
			workflowEngine.scheduleWorkflow(workflowName, referenceID, context, ZohoService.getCurrentUserEmail());

			LOGGER.info("Scheduled workflow instance:  for monitor: " + monitor.getId() + " and product: " + firstProduct.getProductName());

		}
		catch(Exception e)
		{
			LOGGER.log(java.util.logging.Level.SEVERE, "Exception in scheduleBuildMonitoring", e);

			if(context != null)
			{
				ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, message, "Failed to schedule build monitoring. Error : " + e.getMessage());
			}
			throw new AppException("Failed to schedule build monitoring");
		}
	}

	private BuildRequest createBuildRequest(String branchName, String productId, String userNames)
	{
		BuildLog buildLog = new BuildLog();
		buildLog.setCheckoutLabel(branchName);
		buildLog.setStatus("Start");
		buildLog.setReportNeeded("true");
		buildLog.setBuildType("FULLBUILD");
		buildLog.setStartedFrom("Webhost");
		buildLog.setCustomizeInfo("JAVA_VERSION=JAVA17,BUILD_TASKS=COMPLETE,PATCH_BUILD_CHANGESET=NA");
		buildLog.setSuccessMail(userNames);
		buildLog.setErrorMail(userNames);
		buildLog.setSecurityReportNeeded("false");
		buildLog.setSelected("true");
		buildLog.setProductId(productId);
		buildLog.setInstantResponse("true");

		BuildRequest request = new BuildRequest();
		request.setBuildLog(buildLog);
		return request;
	}

	public void triggerHacksaw(String buildURL)
	{
		try
		{
			String apiToken = AppProperties.getProperty("zoho.build.api.token");
			String integApiUrl = AppProperties.getProperty("zoho.build.api.url") + "/api/v1/hacksaw";

			HttpHeaders headers = new HttpHeaders();
			headers.setContentType(MediaType.APPLICATION_JSON);
			headers.set("PRIVATE-TOKEN", apiToken);

			JSONObject payload = new JSONObject()
				.put("hacksaw_product_name", JSONObject.NULL)
				.put("hacksaw_reference_id", JSONObject.NULL)
				.put("binary_name", JSONObject.NULL)
				.put("report_link", JSONObject.NULL)
				.put("alternative_binary_name", JSONObject.NULL)
				.put("source_zip_name", JSONObject.NULL)
				.put("static_zip_name", JSONObject.NULL)
				.put("status", false)
				.put("message", JSONObject.NULL)
				.put("build_url", buildURL)
				.put("blocking_issue_count", JSONObject.NULL);

			HttpEntity<String> entity = new HttpEntity<>(payload.toString(), headers);

			ResponseEntity<String> response = restTemplate.exchange(
				integApiUrl,
				HttpMethod.POST,
				entity,
				String.class
			);

			//LOGGER.info("Integ triggered hacksaw for " + buildURL + ", status: " + response.getStatusCode() + ", body: " + response.getBody());
		}
		catch(Exception e)
		{
			LOGGER.log(java.util.logging.Level.SEVERE, "Failed to trigger hacksaw for  " + buildURL, e);
		}
	}

	public BuildResponse checkBuildStatus(Long buildId)
	{
		try
		{
			String apiToken = AppProperties.getProperty("zoho.build.api.token");
			String statusUrl = AppProperties.getProperty("zoho.build.api.url") + "/api/v1/buildlogs?id=" + buildId;

			HttpHeaders headers = new HttpHeaders();
			headers.set("PRIVATE-TOKEN", apiToken);
			HttpEntity<String> entity = new HttpEntity<>(headers);

			ResponseEntity<String> response = restTemplate.exchange(
				statusUrl,
				HttpMethod.GET,
				entity,
				String.class
			);

			JsonNode responseNode = objectMapper.readTree(response.getBody());

			if(responseNode.has("buildlogs") && responseNode.get("buildlogs").isArray())
			{
				JsonNode buildlogsArray = responseNode.get("buildlogs");
				if(!buildlogsArray.isEmpty())
				{
					JsonNode buildlog = buildlogsArray.get(0);
					if(buildlog.has("status"))
					{
						String status = buildlog.get("status").asText();
						Long logId = buildlog.has("id") ? buildlog.get("id").asLong() : buildId;
						String productId = buildlog.has("product_id") ? buildlog.get("product_id").asText() : null;
						String buildType = buildlog.has("build_type") ? buildlog.get("build_type").asText() : null;
						String checkoutLabel = buildlog.has("checkout_label") ? buildlog.get("checkout_label").asText() : null;
						String duration = buildlog.has("duration") ? buildlog.get("duration").asText() : null;
						String url = buildlog.has("url") ? buildlog.get("url").asText() : null;
						String releaseVersion = buildlog.has("release_version") && !buildlog.get("release_version").isNull() ? buildlog.get("release_version").asText() : null;

						BuildResponse buildResponse = new BuildResponse(true, "Build status retrieved", logId, status);
						buildResponse.setProductId(productId);
						buildResponse.setBuildType(buildType);
						buildResponse.setCheckoutLabel(checkoutLabel);
						buildResponse.setDuration(duration);
						buildResponse.setUrl(url);
						buildResponse.setReleaseVersion(releaseVersion);

						if("Success".equals(status))
						{
							buildResponse.setMessage("BUILD_SUCCESS");
						}
						else if("Failure".equals(status) || "Error".equals(status) || status.contains("Stopped"))
						{
							buildResponse.setMessage("BUILD_FAILED");
							buildResponse.setSuccess(false);
						}
						else
						{
							buildResponse.setMessage("BUILD_IN_PROGRESS");
						}

						return buildResponse;
					}
				}
			}

			return new BuildResponse(false, "UNKNOWN");
		}
		catch(Exception e)
		{
			LOGGER.warning("Failed to check build status for ID " + buildId + ": " + e.getMessage());
			return new BuildResponse(false, "ERROR", null, null);
		}
	}

	private BuildResponse callBuildApi(BuildRequest request)
	{
		try
		{
			String apiToken = AppProperties.getProperty("zoho.build.api.token");
			String buildApiUrl = AppProperties.getProperty("zoho.build.api.url") + "/api/v1/buildlogs";

			HttpHeaders headers = new HttpHeaders();
			headers.setContentType(MediaType.APPLICATION_JSON);
			headers.set("PRIVATE-TOKEN", apiToken);

			String jsonPayload = objectMapper.writeValueAsString(request);
			HttpEntity<String> entity = new HttpEntity<>(jsonPayload, headers);

			ResponseEntity<String> response = restTemplate.exchange(
				buildApiUrl,
				HttpMethod.POST,
				entity,
				String.class
			);

			BuildResponse buildResponse = getBuildResponse(response.getBody());

			if(Objects.nonNull(buildResponse))
			{
				return buildResponse;
			}
			return new BuildResponse(false, "Request failed. Please try again later.");

		}
		catch(Exception e)
		{
			return new BuildResponse(false, "Request failed. Please try again later.");
		}
	}

	private BuildResponse callPatchBuildApi(String product, String branchName)
	{
		try
		{
			String apiToken = AppProperties.getProperty("zoho.build.api.token");
			String buildApiUrl = AppProperties.getProperty("zoho.build.api.url") + "/api/v1/patch_build_details";

			HttpHeaders headers = new HttpHeaders();
			headers.setContentType(MediaType.APPLICATION_JSON);
			headers.set("PRIVATE-TOKEN", apiToken);

			String patchBuildInURL = ZohoService.getPayoutPatchBuildINURL(product, "pre");
			String patchBuildLocalURL = ZohoService.getPatchBuildURL(product, "production", "CT1", "ZOHOPAYOUT");

			if(!patchBuildInURL.equals(patchBuildLocalURL))
			{
				throw new AppException("Contradiction in patch build URLs. Please sync the SAC grid builds in both CT1 and IN. Local URL: " + patchBuildLocalURL + ", IN URL: " + patchBuildInURL);
			}

			JSONObject request = new JSONObject()
				.put("stage", "pre")
				.put("subgrid", "SAC")
				.put("grid_value", AppProperties.getProperty("zoho.in.dc.main"))
				.put("product_id", IntegService.getProductConfig(product).getId())
				.put("checkout_label", branchName)
				.put("product_name", "ZOHOPAYOUT")
				.put("security_report_needed", "true")
				.put("patch_build_url", patchBuildInURL);

			HttpEntity<String> entity = new HttpEntity<>(request.toString(), headers);

			String response = AppContextHolder.getBean(RestTemplate.class).postForObject(buildApiUrl, entity, String.class);

			BuildResponse buildResponse = getBuildResponse(response);

			if(Objects.nonNull(buildResponse))
			{
				return buildResponse;
			}
			return new BuildResponse(false, "Request failed. Please try again later.");

		}
		catch(AppException e)
		{
			throw e;
		}
		catch(Exception e)
		{
			return new BuildResponse(false, "Request failed. Please try again later.");
		}
	}

	public BuildResponse getBuildResponse(String response) throws JsonProcessingException
	{
		JsonNode responseNode = objectMapper.readTree(response);

		if(!responseNode.has("buildlogs") && !responseNode.has("patch_build_details"))
		{
			return null;
		}
		JsonNode buildlogs = responseNode.has("patch_build_details") ? responseNode.get("patch_build_details") : responseNode.get("buildlogs");
		buildlogs = buildlogs.isArray() ? buildlogs.get(0) : buildlogs;

		Long buildId = buildlogs.get("id").asLong();
		String status = buildlogs.has("status") ? buildlogs.get("status").asText() : "Unknown";
		String productId = buildlogs.has("product_id") ? buildlogs.get("product_id").asText() : null;
		String buildType = buildlogs.has("build_type") ? buildlogs.get("build_type").asText() : null;
		String checkoutLabel = buildlogs.has("checkout_label") ? buildlogs.get("checkout_label").asText() : null;
		String duration = buildlogs.has("duration") ? buildlogs.get("duration").asText() : null;
		String url = buildlogs.has("url") ? buildlogs.get("url").asText() : null;
		String commit = buildlogs.has("build_label") ? buildlogs.get("build_label").asText() : null;
		String releaseVersion = buildlogs.has("release_version") ? buildlogs.get("release_version").asText() : null;
		String patchBuildURL = buildlogs.has("patch_build_url") ? buildlogs.get("patch_build_url").asText() : null;

		BuildResponse buildResponse = new BuildResponse(true, "Build has been started successfully", buildId, status);
		buildResponse.setProductId(productId);
		buildResponse.setBuildType(buildType);
		buildResponse.setCheckoutLabel(checkoutLabel);
		buildResponse.setDuration(duration);
		buildResponse.setUrl(url);
		buildResponse.setBuildLogId(buildId);
		buildResponse.setCommitSHA(commit);
		buildResponse.setReleaseVersion(releaseVersion);
		buildResponse.setPatchBuildUrl(patchBuildURL);

		return buildResponse;
	}

}
