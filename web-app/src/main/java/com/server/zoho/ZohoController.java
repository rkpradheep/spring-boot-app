package com.server.zoho;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import org.apache.commons.codec.binary.Hex;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.http.client.methods.HttpPost;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jose4j.base64url.Base64Url;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.server.framework.common.AppContextHolder;
import com.server.framework.common.AppProperties;
import com.server.framework.common.CommonService;
import com.server.framework.common.CustomBiFunction;
import com.server.framework.common.DateUtil;
import com.server.framework.entity.ConfigurationEntity;
import com.server.framework.error.AppException;
import com.server.framework.http.HttpService;
import com.server.framework.http.HttpContext;
import com.server.framework.http.HttpResponse;
import com.server.framework.job.TaskEnum;
import com.server.framework.security.SecurityUtil;
import com.server.framework.service.ConfigurationService;
import com.server.framework.service.JobService;
import com.server.framework.service.OAuthService;
import com.server.framework.builder.ApiResponseBuilder;
import com.server.framework.workflow.WorkflowEngine;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.framework.workflow.model.WorkflowStatus;
import com.server.zoho.entity.BuildProductEntity;
import com.server.zoho.service.BuildProductService;

@RestController
@RequestMapping("/api/v1")
public class ZohoController
{

	private static final Hex HEX = new Hex();
	@Autowired
	private OAuthService oAuthService;

	@Autowired
	private BuildAutomationService buildAutomationService;

	@Autowired
	private WorkflowEngine workflowEngine;

	private static final Logger LOGGER = Logger.getLogger(ZohoController.class.getName());

	@PostMapping("/zoho/migration/confirm")
	public ResponseEntity<Map<String, Object>> confirmMetaDataMigration(@RequestParam(name = "workflow_id") String workflowId, @RequestParam(name = "build_id") String buildId, @RequestParam(name = "is_abort") boolean isAbort)
		throws Exception
	{
		Optional<WorkflowInstance> instanceOpt = workflowEngine.getInstance(workflowId);

		if(!instanceOpt.isPresent())
		{
			return ResponseEntity.badRequest().body(ApiResponseBuilder.error(
				"Workflow not found with ID: " + workflowId,
				400
			));
		}

		WorkflowInstance instance = instanceOpt.get();

		if(instance.getStatus() != WorkflowStatus.SUSPENDED)
		{
			return ResponseEntity.badRequest().body(ApiResponseBuilder.error(
				"Cannot do confirmation for a migration for workflow that is not suspended. Current status: " + instance.getStatus(),
				400
			));
		}

		Map<String, Object> context = (Map<String, Object>) instance.getContext();

		String sdMigrationUrl = AppProperties.getProperty(isAbort ? "zoho.sd.isu.quit.migration.api.url" : "zoho.sd.isu.continue.migration.api.url");

		HttpContext httpContext = new HttpContext(sdMigrationUrl, "GET");
		httpContext.setHeader("Authorization", ZohoService.getSDAccessToken());
		httpContext.setParam("build_id", buildId);

		HttpResponse httpResponse = AppContextHolder.getBean(HttpService.class).makeNetworkCall(httpContext);
		String sdResponse = httpResponse.getStringResponse();

		LOGGER.info("SD Migration confirmation Response : " + sdResponse);

		boolean isSuccessful;
		String migrationUpdateMessage = "";
		try
		{
			JSONObject responseJSON = new JSONObject(sdResponse);
			isSuccessful = !responseJSON.getJSONObject("meta").getString("response").equals("failure");
			JSONArray dataArray = responseJSON.optJSONArray("data");
			migrationUpdateMessage = dataArray != null ? dataArray.getString(0) : null;
		}
		catch(Exception e) //workaround to sd migration confirmation api. Receiving html error but request is processed
		{
			isSuccessful = true;
		}


		String message = isAbort ? (isSuccessful ? "Migration aborted successfully" : "Migration abortion failed: " + migrationUpdateMessage) :
			isSuccessful ? "Migration confirmed successfully" : "Migration confirmation failed: " + migrationUpdateMessage;

		String initiatorMessage = "\n\nInitiated By : " +"{@" + ZohoService.getCurrentUserEmail() + "}";
		ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", message + initiatorMessage);
		if(isSuccessful)
		{
			JSONObject data = new JSONObject()
				.put("message_id", context.get("messageID"))
				.put("gitlab_issue_id", context.get("gitlabIssueID"))
				.put("server_repo_name", context.get("serverProductName"))
				.put("monitor_id", workflowId)
				.put("product_id", context.get("productId"))
				.put("build_id", buildId);

			AppContextHolder.getBean(JobService.class).scheduleJob(TaskEnum.SD_MIGRATION_STATUS_POLL_TASK.getTaskName(), data.toString(), DateUtil.ONE_MINUTE_IN_MILLISECOND);
		}

		Map<String, Object> response = isSuccessful ? ApiResponseBuilder.success(message, null) : ApiResponseBuilder.error(message, HttpStatus.BAD_REQUEST.value());
		return ResponseEntity.ok(response);
	}

	@PostMapping("/zoho/migration/initiate")
	public ResponseEntity<Map<String, Object>> initiateMetaMigration(@RequestParam(name = "product_name") String serverRepoName, @RequestParam(name = "workflow_id") String workflowId)
		throws Exception
	{
		Optional<WorkflowInstance> instanceOpt = workflowEngine.getInstance(workflowId);

		if(!instanceOpt.isPresent())
		{
			return ResponseEntity.badRequest().body(ApiResponseBuilder.error(
				"Workflow not found with ID: " + workflowId,
				400
			));
		}

		WorkflowInstance instance = instanceOpt.get();

		if(instance.getStatus() != WorkflowStatus.SUSPENDED)
		{
			return ResponseEntity.badRequest().body(ApiResponseBuilder.error(
				"Cannot initiate a migration for workflow that is not suspended. Current status: " + instance.getStatus(),
				400
			));
		}

		Map<String, Object> context = (Map<String, Object>) instance.getContext();
		String milestoneVersion = instance.getVariable("milestoneVersion");
		Boolean isDestructiveChange = Boolean.TRUE.equals(context.get("isDestructiveChange"));
		String migrationLabel = (String) context.get("migrationLabel");
		String buildStage = (String) context.get("buildStage");

		JSONObject buildOptions = new JSONObject()
			.put("destructive_change", isDestructiveChange)
			.put("add_migration", false)
			.put("kill_query", false)
			.put("is_threads_configurable", false)
			.put("skip_migration_webhooks", false)
			.put("migration_list", false)
			.put("migration_class", "com.adventnet.sas.upgrade.isu.ISMDefaultUpgradeHandler")
			.put("number_of_threads", 0)
			.put("script_update_alone", false);

		JSONArray notifyTo = new JSONArray().put("pradheep.rkd@zohocorp.com");

		String sdBuildUpdateUrl = AppProperties.getProperty("zoho.sd.migration.api.url");
		sdBuildUpdateUrl = StringUtils.contains(serverRepoName, "tpap_server") ? AppProperties.getProperty("zoho.zpaytpap.sd.migration.api.url") : sdBuildUpdateUrl;

		String serviceName = "ZPayTPAP";
		String productName =  buildStage.equals("CT") ? "ZPAYTPAP_MIGRATION" : "ZPAYTPAP";
		if(StringUtils.equals(productName, "ZPAYTPAP"))
		{
			sdBuildUpdateUrl = sdBuildUpdateUrl.replace("ZPAYTPAP_MIGRATION", "ZPAYTPAP");
		}

		if(StringUtils.equals("payout_server", serverRepoName))
		{
			serviceName = "Payout";
			productName = "PAYOUTMIGRATION_IN";
		}

		if(StringUtils.equals("tpap_server_sandbox", serverRepoName))
		{
			serviceName = "ZPaySandbox";
			productName = "ZPAYSANDBOX";
			sdBuildUpdateUrl =  AppProperties.getProperty("zoho.zpaytpap.sd.migration.api.url").replace("ZPayTPAP", "ZPaySandbox").replace("ZPAYTPAP_MIGRATION", "ZPAYSANDBOX");
		}

		String dc = buildStage.equals("CT") ? "CT1" : buildStage.equals("SEZ") ? "CSEZ" : StringUtils.contains(serverRepoName, "tpap_server") ? AppProperties.getProperty("zoho.zpayin.dc.main") : AppProperties.getProperty("zoho.in.dc.main");

		String buildUrl = ZohoService.getBuildURLForMilestone(serverRepoName, milestoneVersion);
		JSONObject sdBuildUpdatePayload = new JSONObject()
			.put("service_name", serviceName)
			.put("product_name", productName)
			.put("data_center", dc)
			.put("region", buildStage)
			.put("deployment_mode", "live")
			.put("build_stage", "production")
			.put("build_url", buildUrl)
			.put("build_options", buildOptions)
			.put("notify_to", notifyTo)
			.put("comment", migrationLabel)
			.put("is_grid_edited", false)
			.put("alternate_url", false)
			.put("ro_sync_disabled", 0)
			.put("mig_type", "0")
			.put("run_as", "")
			.put("migration_label", migrationLabel)
			.put("url_upload", false)
			.put("provision_type", "migration");

		HttpHeaders headers = new HttpHeaders();
		headers.set("Authorization", ZohoService.getSDAccessToken());
		headers.setContentType(MediaType.APPLICATION_JSON);

		HttpEntity<String> requestEntity = new HttpEntity<>(sdBuildUpdatePayload.toString(), headers);
		String sdResponse = AppContextHolder.getBean(RestTemplate.class).postForObject(sdBuildUpdateUrl, requestEntity, String.class);

		LOGGER.info("SD Migration Update Response : " + sdResponse);

		JSONObject responseJSON = new JSONObject(sdResponse);
		boolean isSuccessful = responseJSON.optString("code", "").equals("SUCCESS");
		String migrationUpdateMessage = responseJSON.getString("message");

		String message = isSuccessful ? "Migration initiated successfully" : "Migration initiation failed: " + migrationUpdateMessage;
		Map<String, Object> response = isSuccessful ? ApiResponseBuilder.success(message, null) : ApiResponseBuilder.error(message, HttpStatus.BAD_REQUEST.value());

		String initiatorMessage = "\n\nInitiated By : " +  "{@" + ZohoService.getCurrentUserEmail() + "}";
		ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", message + initiatorMessage);

		if(isSuccessful)
		{
			try
			{
				Thread.sleep(DateUtil.ONE_MINUTE_IN_MILLISECOND);
			}
			catch(InterruptedException e)
			{
				LOGGER.warning("Sleep interrupted");
			}

			int maxAttempts = 6;
			int currentAttempt = 0;

			String buildId = responseJSON.getJSONArray("details").getJSONObject(0).get("build_id") + "";

			while(currentAttempt < maxAttempts)
			{
				currentAttempt++;

				String sdISUFileContentFetch = AppProperties.getProperty("zoho.sd.isu.filecontent.api.url");
				HttpContext httpContext = new HttpContext(sdISUFileContentFetch, "GET");
				httpContext.setHeader("Authorization", ZohoService.getSDAccessToken());
				httpContext.setParam("build_id", buildId);

				HttpResponse httpResponse = AppContextHolder.getBean(HttpService.class).makeNetworkCall(httpContext);
				JSONObject jsonResponse = new JSONObject(httpResponse.getStringResponse());
				JSONArray fileData = jsonResponse.optJSONArray("fileData");
				if(fileData != null)
				{
					String diffData = fileData.getString(0);
					LOGGER.info("Fetched ISU file content for build ID " + buildId + ": " + diffData);
					response.put("isu_file_content", diffData);
					ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", "ISU File Content for build ID " + buildId + ": \n\n\n" + diffData);

					String confirmation = "Meta Data Migration [Continue]($1) [Quit]($2) \n\n" + "{@" + ZohoService.getCurrentUserEmail() + "}";

					JSONObject continueReference = new JSONObject()
						.put("type", "button")
						.put("object", new JSONObject()
							.put("label", "Continue")
							.put("action", new JSONObject()
								.put("type", "invoke.function")
								.put("data", new JSONObject().put("name", "confirmmetamigration")))
							.put("arguments", new JSONObject()
								.put("key", "continuemigration")
								.put("value", workflowId + "|" + buildId + "|" + "continue")
								.put("type", "+")
							));

					JSONObject abortReference = new JSONObject()
						.put("type", "button")
						.put("object", new JSONObject()
							.put("label", "Abort")
							.put("action", new JSONObject()
								.put("type", "invoke.function")
								.put("data", new JSONObject().put("name", "confirmmetamigration")))
							.put("arguments", new JSONObject()
								.put("key", "quitmigration")
								.put("value", workflowId + "|" + buildId + "|" + "abort")
								.put("type", "+")
							));

					JSONObject references = new JSONObject();
					references.put("1", continueReference);
					references.put("2", abortReference);
					ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), (String) context.get("messageID"), null, null, "MASTER BUILD", confirmation, references);
					return ResponseEntity.ok(response);
				}
				try
				{
					Thread.sleep(DateUtil.ONE_SECOND_IN_MILLISECOND * 10);
				}
				catch(InterruptedException e)
				{
					LOGGER.warning("Sleep interrupted, attempt " + currentAttempt + " of " + maxAttempts);
				}
			}

			ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", "Failed to fetch DD-DIFF for build id: " + buildId + ". Please check and continue in SD.");

		}
		return ResponseEntity.ok(response);
	}

	@PostMapping("/zoho/isc")
	public ResponseEntity<Map<String, Object>> getISC(@RequestParam(name = "service") String service,
		@RequestParam(name = "dc") String dc,
		HttpServletRequest request)
	{
		try
		{
			String iscData = generateISCSignature(service, dc);
			Map<String, Object> response = ApiResponseBuilder.success("ISC data generated successfully", iscData);
			return ResponseEntity.ok(response);
		}
		catch(Exception e)
		{
			Map<String, Object> response = ApiResponseBuilder.error("Failed to generate ISC data: " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@PostMapping("/zoho/mark-as-test-org")
	public ResponseEntity<Map<String, Object>> markAsTestOrg(@RequestParam(name = "service") String service, @RequestParam(name = "dc") String dc, @RequestParam(name = "zsid") String zsid)
	{
		return markAsPaidOrTestOrg(service, dc, zsid, false, false);
	}

	@PostMapping("/zoho/mark-as-paid-org")
	public ResponseEntity<Map<String, Object>> markAsPaidOrg(@RequestParam(name = "service") String service, @RequestParam(name = "dc") String dc, @RequestParam(name = "zsid") String zsid)
	{
		return markAsPaidOrTestOrg(service, dc, zsid, true, false);
	}

	@PostMapping("/zoho/mark-as-non-test-org")
	public ResponseEntity<Map<String, Object>> markAsNonTestOrg(@RequestParam(name = "service") String service, @RequestParam(name = "dc") String dc, @RequestParam(name = "zsid") String zsid)
	{
		return markAsPaidOrTestOrg(service, dc, zsid, false, true);
	}

	@PostMapping("/zoho/org-count-increment")
	public ResponseEntity<Map<String, Object>> increaseOrgCount(@RequestParam(name = "service") String service, @RequestParam(name = "dc") String dc, @RequestParam(name = "zuid") String zuid, @RequestParam(name = "count") String count)
	{
		try
		{
			if(StringUtils.isEmpty(zuid))
			{
				throw new AppException("ZUID is required");
			}

			if(!StringUtils.isNumeric(count) || Integer.parseInt(count) < 1 || Integer.parseInt(count) > 500)
			{
				throw new AppException("Invalid count value. Value should be between 1 and 500");
			}

			if(service.equals("books"))
			{
				String query = AppProperties.getProperty("sas.".concat(service).concat(".orgcount.increment.query")).replace("{ZUID}", zuid).replace("{ORG_COUNT}", count);
				Map<String, Object> serviceCredentials = (Map<String, Object>) AppContextHolder.getBean(SASController.class).getServicesCredentials(null).get(service + "-" + dc);
				JSONObject credentials = new JSONObject()
					.put("service", service)
					.put("dc", dc)
					.put("zsid", "ServiceOrgSpace")
					.put("server", serviceCredentials.get("server"))
					.put("ip", serviceCredentials.get("ip"))
					.put("user", serviceCredentials.get("user"))
					.put("password", serviceCredentials.get("password"))
					.put("query", query);

				AppContextHolder.getBean(SASController.class).handleSasRequest(credentials);

				String key = zuid.concat("_1");
				deleteKeyFromRedis(service, dc, key, 4, AppProperties.getProperty("redis.books.org.increment.key.cluster.ip"));
			}

			String successMessage = "Org count increased successfully";
			Map<String, Object> response = ApiResponseBuilder.create().message(successMessage).build();
			return ResponseEntity.ok(response);
		}
		catch(Exception e)
		{
			String errorMessage = "Failed to increase org count: ";
			Map<String, Object> response = ApiResponseBuilder.error(errorMessage + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	public ResponseEntity<Map<String, Object>> markAsPaidOrTestOrg(String service, String dc, String zsid, boolean isPaidOrgMarking, boolean isNonTestOrgMarking)
	{
		try
		{
			if(StringUtils.isEmpty(zsid))
			{
				throw new AppException("ZSID is required");
			}

			String parentService = service;
			parentService = List.of("invoice", "erp", "inventory", "expense", "payroll").contains(service) ? "books" : parentService;

			String queryKey = isNonTestOrgMarking ? "markasnontestorg" : isPaidOrgMarking ? "markaspaidorg" : "markastestorg";
			String query = AppProperties.getProperty("sas." + (isPaidOrgMarking ? service : parentService) + "." + queryKey + ".query").replace("{ZSID}", zsid);
			Map<String, Object> serviceCredentials = (Map<String, Object>) AppContextHolder.getBean(SASController.class).getServicesCredentials(null).get(parentService + "-" + dc);
			JSONObject credentials = new JSONObject()
				.put("service", parentService)
				.put("dc", dc)
				.put("zsid", zsid)
				.put("server", serviceCredentials.get("server"))
				.put("ip", serviceCredentials.get("ip"))
				.put("user", serviceCredentials.get("user"))
				.put("password", serviceCredentials.get("password"))
				.put("query", query);

			AppContextHolder.getBean(SASController.class).handleSasRequest(credentials);

			if(service.equals("books"))
			{
				String key = isPaidOrgMarking ? "AST_".concat(zsid).concat("_1") : "OST_".concat(zsid);
				deleteKeyFromRedis(parentService, dc, key, 14, null);
			}
			else if(service.equals("erp"))
			{
				String key = isPaidOrgMarking ? "AST_".concat(zsid).concat("_14") : "OST_".concat(zsid);
				deleteKeyFromRedis(parentService, dc, key, 14, null);
			}

			String successMessage = "Marked as test org successfully";
			successMessage = isPaidOrgMarking ? "Marked as paid org successfully" : isNonTestOrgMarking ? "Marked as non-test org successfully" : successMessage;
			Map<String, Object> response = ApiResponseBuilder.create().message(successMessage).build();
			return ResponseEntity.ok(response);
		}
		catch(Exception e)
		{
			String errorMessage = "Operation Failed: ";
			Map<String, Object> response = ApiResponseBuilder.error(errorMessage + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	private void deleteKeyFromRedis(String service, String dc, String key, int db, String ip)
	{
		JedisPoolConfig jedisConfig = new JedisPoolConfig();
		jedisConfig.setMaxTotal(1);
		jedisConfig.setMaxWait(Duration.ofSeconds(5));
		String concat = "redis.".concat(service).concat("-").concat(dc);
		ip = StringUtils.defaultIfEmpty(ip, AppProperties.getProperty(concat.concat(".ip")));
		String user = AppProperties.getProperty(concat.concat(".user"));
		String password = AppProperties.getProperty(concat.concat(".password"));
		try(JedisPool jedisPool = new JedisPool(jedisConfig, ip, 6379, 5000, 5000, user, password, db, null, false, null, null, null))
		{
			try(Jedis jedis = jedisPool.getResource())
			{
				Map val = jedis.hgetAll(key);
				if(Objects.nonNull(val) && !val.isEmpty())
				{
					jedis.del(key);
				}
			}
		}
	}

	@PostMapping("/zoho/ear")
	public ResponseEntity<Map<String, Object>> doEARDecryption(@RequestBody Map<String, String> requestBody,
		HttpServletRequest request)
	{
		try
		{
			String service;
			String dc;
			String keyLabel;
			String cipherText;
			boolean isOEK;
			boolean isSearchable;

			service = requestBody.get("service");
			dc = requestBody.get("dc");
			keyLabel = requestBody.get("key_label");
			cipherText = requestBody.get("cipher_text");
			isOEK = Boolean.parseBoolean(requestBody.get("is_oek"));
			isSearchable = Objects.isNull(requestBody.get("is_searchable")) || Boolean.parseBoolean(requestBody.get("is_searchable"));

			String decryptedData = doEARDecryption(service, dc, keyLabel, cipherText, isOEK, isSearchable);
			Map<String, Object> response = ApiResponseBuilder.success("EAR data processed successfully", decryptedData);
			return ResponseEntity.ok(response);
		}
		catch(Exception e)
		{
			Map<String, Object> response = ApiResponseBuilder.error("Failed to process EAR data: " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@PostMapping("/zoho/jobs")
	public ResponseEntity<Map<String, Object>> handleZohoJobs(@RequestBody Map<String, String> requestBody, HttpServletRequest request) throws Exception
	{

		String service = requestBody.get("service");
		Pair<Long, Long> userIdCustomerIdPair = TaskEngineService.getUserIdCustomerIdPair(new JSONObject(requestBody));
		long userId = userIdCustomerIdPair.getKey();
		long customerId = userIdCustomerIdPair.getValue();

		String dc = requestBody.get("dc");
		String serviceId = AppProperties.getProperty("taskengine." + service + "-" + dc + ".service.id");
		String queueName = requestBody.get("thread_pool");
		String operation = requestBody.get("operation");

		if(StringUtils.equals("get_all", operation))
		{
			if(StringUtils.isEmpty(queueName))
			{
				throw new AppException("Thread Pool Name is mandatory");
			}
			if(userId == -1L && customerId == -1L)
			{
				throw new AppException("Please provide DataSpace Name, User Id or Customer Id");
			}
			List<Map<String, Object>> jobs = TaskEngineService.getInstance(dc, serviceId, queueName).getAllJobsForUser(userId, customerId);
			Map<String, Object> response = ApiResponseBuilder.success("Jobs fetched successfully", jobs);
			return ResponseEntity.ok(response);
		}

		String className = requestBody.get("class_name");
		Integer delaySeconds = StringUtils.isEmpty(requestBody.get("delay")) ? null : Integer.parseInt((requestBody.get("delay")));
		List<Long> jobIdList = Arrays.stream(requestBody.get("job_id").split(",")).map(String::trim).map(Long::parseLong).toList();
		long jobId = jobIdList.get(0);
		String retryRepetition = requestBody.get("retry_repetition");
		String repetition = requestBody.get("repetition");
		boolean isRepetitive = Boolean.parseBoolean(requestBody.get("is_repetitive"));

		if(StringUtils.equals("get", operation))
		{
			Map<String, Object> jobDetails = TaskEngineService.getInstance(dc, serviceId, queueName).getJobDetails(jobId, customerId);
			Map<String, Object> response = ApiResponseBuilder.success("Job details retrieved successfully", jobDetails);
			return ResponseEntity.ok(response);
		}

		if(StringUtils.equals("add", operation))
		{
			String result = !isRepetitive ?
				TaskEngineService.getInstance(dc, serviceId, queueName).addOrUpdateOTJ(jobIdList, className, retryRepetition, delaySeconds, userId, customerId) :
				TaskEngineService.getInstance(dc, serviceId, queueName).addOrUpdateRepetitiveJob(jobId, className, repetition, retryRepetition, delaySeconds, userId, customerId);
			Map<String, Object> response = ApiResponseBuilder.success(result, null);
			return ResponseEntity.ok(response);
		}
		else if(StringUtils.equals("delete", operation))
		{
			Object result = TaskEngineService.getInstance(dc, serviceId, queueName).deleteJob(jobId, customerId);
			Map<String, Object> response = ApiResponseBuilder.success("Job deleted successfully", result);
			return ResponseEntity.ok(response);
		}

		Map<String, Object> response = ApiResponseBuilder.error("Invalid operation: " + operation, 400);
		return ResponseEntity.badRequest().body(response);
	}

	@PostMapping("/zoho/repetitions")
	public ResponseEntity<Object> handleRepetition(@RequestBody Map<String, String> requestBody,
		HttpServletRequest request) throws Exception
	{
		String service = requestBody.get("service");

		Pair<Long, Long> userIdCustomerIdPair = TaskEngineService.getUserIdCustomerIdPair(new JSONObject(requestBody));
		long userId = userIdCustomerIdPair.getKey();
		long customerId = userIdCustomerIdPair.getValue();

		String dc = requestBody.get("dc");
		String serviceId = AppProperties.getProperty("taskengine." + service + "-" + dc + ".service.id");
		String queueName = requestBody.get("thread_pool");
		String repetitionName = requestBody.get("repetition_name");
		if(StringUtils.isEmpty(repetitionName))
		{
			throw new AppException("Enter a valid value for repetition name");
		}

		boolean isCommon = Boolean.parseBoolean(requestBody.get("is_common"));
		if(!isCommon && userIdCustomerIdPair.getLeft() == -1L)
		{
			throw new AppException("Please provide valid DataSpace Name for non-common repetitions");
		}

		String operation = requestBody.get("operation");
		if(StringUtils.equals("get", operation))
		{
			return ResponseEntity.ok(ApiResponseBuilder.success("Details fetched successfully", TaskEngineService.getInstance(dc, serviceId, queueName).getRepetitionDetails(repetitionName, userId, customerId)));
		}

		if(StringUtils.equals("add_periodic", operation))
		{
			Integer periodicity = Integer.parseInt(StringUtils.defaultIfEmpty(requestBody.get("periodicity"), "-1"));
			periodicity = periodicity == -1 ? null : periodicity;
			Boolean isExecutionStartTimePolicy = Boolean.parseBoolean(requestBody.get("is_execution_start_time_policy"));
			return ResponseEntity.ok(ApiResponseBuilder.create().message(TaskEngineService.getInstance(dc, serviceId, queueName).addOrUpdatePeriodicRepetition(repetitionName, userId, customerId, periodicity, isCommon, isExecutionStartTimePolicy)).build());
		}
		else if(StringUtils.equals("add_calender", operation))
		{
			String hourMinSec = requestBody.get("time");
			String frequency = requestBody.get("frequency");
			String dayOfWeek = requestBody.get("day_of_week");
			String dateOfMonth = requestBody.get("date_of_month");
			return ResponseEntity.ok(ApiResponseBuilder.create().message(TaskEngineService.getInstance(dc, serviceId, queueName).addOrUpdateCalenderRepetition(repetitionName, userId, customerId, isCommon, hourMinSec, frequency, dayOfWeek, dateOfMonth)).build());
		}
		else if(StringUtils.equals("delete", operation))
		{
			return ResponseEntity.ok(ApiResponseBuilder.create().message(TaskEngineService.getInstance(dc, serviceId, queueName).deleteRepetition(repetitionName, userId, customerId)).build());
		}
		return null;
	}

	@GetMapping("/zoho/auth")
	public void authenticateZoho(@RequestParam(name = "code") String authCode, HttpServletResponse httpResponse) throws Exception
	{
		Map<String, Object> response = new HashMap<>();

		String message = "Authentication failed!";

		if(authCode != null && !authCode.isEmpty())
		{
			JSONObject tokenGeneratePayload = new JSONObject()
				.put("code", authCode)
				.put("client_id", AppProperties.getProperty("oauth.in.client.id"))
				.put("client_secret", AppProperties.getProperty("oauth.in.client.secret"))
				.put("redirect_uri", AppProperties.getProperty("oauth.in.client.redirecturi"))
				.put("url", ZohoService.getDomainUrl("accounts", "/oauth/v2/token", "in"));

			Map<String, Object> tokenResponse = oAuthService.generateTokens(tokenGeneratePayload.toMap());

			if((Boolean) tokenResponse.get("success"))
			{
				response.put("success", true);
				response.put("message", "Zoho authentication successful");
				response.put("access_token", tokenResponse.get("access_token"));
				response.put("refresh_token", tokenResponse.get("refresh_token"));
				response.put("expires_in", tokenResponse.get("expires_in"));

				String tokenHeader = "zoho_authenticated_token" + "="
					+ CommonService.getAESEncryptedValue((String) tokenResponse.get("access_token"))
					+ "; Path=/;"
					+ "Max-Age=" + (DateUtil.ONE_DAY_IN_MILLISECOND / 1000) + ";";
				httpResponse.setHeader("Set-Cookie", tokenHeader);
				message = "Authentication is success. Please try now.";
				String origin = SecurityUtil.getCurrentRequest().getParameter("origin");
				if(!StringUtils.startsWith(origin, "/api"))
				{
					httpResponse.sendRedirect(SecurityUtil.getCurrentRequest().getParameter("origin"));
					return;
				}

			}
		}

		String authHtml = "<html><body> " + message + " <script>setTimeout(function() {window.close();}, 2000);</script></body></script>";
		httpResponse.setContentType("text/html");
		httpResponse.getWriter().println(authHtml);
	}

	@PostMapping("/zoho/payout/trigger-build")
	public ResponseEntity<Map<String, Object>> triggerPayoutBuild(@RequestParam("is_migration_required") boolean isMigrationRequired, @RequestParam("is_destructive_change") boolean isDestructiveChange, @RequestParam("migration_label") String migrationLabel)
	{
		try
		{
			Set<String> productsQualifiedForBuild = buildAutomationService.startBuildAutomationForPayout(isMigrationRequired, isDestructiveChange, migrationLabel);
			if(productsQualifiedForBuild.isEmpty())
			{
				Map<String, Object> response = ApiResponseBuilder.error("No products qualified for automatic build", HttpStatus.BAD_REQUEST.value());
				return ResponseEntity.ok(response);
			}

			Map<String, Object> response = ApiResponseBuilder.success("Build triggered successfully", Map.of("products", productsQualifiedForBuild));
			return ResponseEntity.ok(response);
		}
		catch(AppException ae)
		{
			throw ae;
		}
		catch(Exception e)
		{
			Map<String, Object> response = ApiResponseBuilder.error("API call failed : " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@PostMapping("/zoho/zpaytpap/trigger-build")
	public ResponseEntity<Map<String, Object>> triggerZPayTPAPBuild(@RequestParam("is_migration_required") boolean isMigrationRequired, @RequestParam("is_destructive_change") boolean isDestructiveChange, @RequestParam("migration_label") String migrationLabel)
	{
		try
		{
			Set<String> productsQualifiedForBuild = buildAutomationService.startBuildAutomationForZPayTPAP(isMigrationRequired, isDestructiveChange, migrationLabel);
			if(productsQualifiedForBuild.isEmpty())
			{
				Map<String, Object> response = ApiResponseBuilder.error("No products qualified for automatic build", HttpStatus.BAD_REQUEST.value());
				return ResponseEntity.ok(response);
			}

			Map<String, Object> response = ApiResponseBuilder.success("Build triggered successfully", Map.of("products", productsQualifiedForBuild));
			return ResponseEntity.ok(response);
		}
		catch(AppException ae)
		{
			throw ae;
		}
		catch(Exception e)
		{
			Map<String, Object> response = ApiResponseBuilder.error("API call failed : " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@PostMapping("/zoho/payout/upload-to-idc")
	public ResponseEntity<Map<String, Object>> uploadToIDC(@RequestParam("product_name") String productName, String stage)
	{
		try
		{
			Map<String, Object> context = null;
			List<Pair<String, String>> milestoneAndCommentList = ZohoService.getLatestMilestoneAndCommentForBuildUpload(productName, stage);
			if(Objects.isNull(milestoneAndCommentList) || milestoneAndCommentList.isEmpty())
			{
				Map<String, Object> response = ApiResponseBuilder.error("No milestone found to update build", HttpStatus.BAD_REQUEST.value());
				return ResponseEntity.ok(response);
			}

			Pair<String, String> milestoneAndCommentPair = milestoneAndCommentList.get(0);

			String monitorId = SecurityUtil.getCurrentRequest().getParameter("monitor_id");
			if(StringUtils.isNotEmpty(monitorId))
			{
				Optional<WorkflowInstance> workflowInstanceOptional = AppContextHolder.getBean(WorkflowEngine.class).getInstance(monitorId);
				if(workflowInstanceOptional.isEmpty())
				{
					Map<String, Object> response = ApiResponseBuilder.error("Invalid monitor id provided", HttpStatus.BAD_REQUEST.value());
					return ResponseEntity.ok(response);
				}
				WorkflowInstance workflowInstance = workflowInstanceOptional.get();
				context = (Map<String, Object>) workflowInstance.getContext();

				Optional<BuildProductEntity> buildProductEntityOptional = AppContextHolder.getBean(BuildProductService.class).getProductsForMonitor(Long.valueOf(monitorId)).stream().filter(buildProductEntity -> StringUtils.contains(buildProductEntity.getProductName(), productName)).findFirst();
				if(buildProductEntityOptional.isEmpty())
				{
					Map<String, Object> response = ApiResponseBuilder.error("No product found for the given monitor id and product name", HttpStatus.BAD_REQUEST.value());
					return ResponseEntity.ok(response);
				}
				String milestoneVersion = buildProductEntityOptional.get().getMilestoneVersion();

				boolean matchFound = false;
				for(Pair<String, String> mCPair : milestoneAndCommentList)
				{
					if(StringUtils.equals(milestoneVersion, mCPair.getLeft()))
					{
						milestoneAndCommentPair = mCPair;
						matchFound = true;
						break;
					}
				}

				if(!matchFound)
				{
					String initiatorEmail = ZohoService.getCurrentUserEmail();
					String initiatorMessage = StringUtils.equals(initiatorEmail, "SCHEDULER") ? initiatorEmail : "{@" + initiatorEmail + "}";
					initiatorMessage = "\n\nInitiated By : " + initiatorMessage;

					ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", "Milestone version mismatch for the current build and latest milestone build updated in SD" + initiatorMessage);
					Map<String, Object> response = ApiResponseBuilder.error("Milestone version mismatch for the current build and latest milestone build updated in SD", HttpStatus.BAD_REQUEST.value());
					return ResponseEntity.ok(response);
				}
			}

			String comment = milestoneAndCommentPair.getRight();
			comment = comment.replaceAll("(.*)\\(\\s*Initiated by .*", "$1").trim();

			String initiatorDetails = StringUtils.EMPTY;

			if(StringUtils.isNotEmpty(ZohoService.getCurrentUserEmail()))
			{
				initiatorDetails = " ( Initiated by " + ZohoService.getCurrentUserEmail() + " )";
			}

			String sdResponse;
			if(StringUtils.contains(productName, "tpap_server"))
			{
				sdResponse = ZohoService.uploadBuild(productName, milestoneAndCommentPair.getLeft(), AppProperties.getProperty("zoho.zpayin.dc.main"), "ZPAYIN", stage, comment + initiatorDetails, false, null);
			}
			else
			{
				sdResponse = ZohoService.uploadBuild(productName, milestoneAndCommentPair.getLeft(), AppProperties.getProperty("zoho.in.dc.main"), "IN", stage, comment + initiatorDetails, false, null);
			}

			JSONObject responseJSON = new JSONObject(sdResponse);
			boolean isUploadSuccessful = responseJSON.optString("code", "").equals("SUCCESS");
			String preBuildMessage = responseJSON.get("message").toString();

			String message = isUploadSuccessful ? "Build update to " + stage + " initiated successfully" : "Build upload to " + stage + " failed: " + preBuildMessage;
			Map<String, Object> response = isUploadSuccessful ? ApiResponseBuilder.success(message, null) : ApiResponseBuilder.error(message, HttpStatus.BAD_REQUEST.value());

			if(Objects.nonNull(context))
			{
				String initiatorEmail = ZohoService.getCurrentUserEmail();
				String initiatorMessage = StringUtils.equals(initiatorEmail, "SCHEDULER") ? initiatorEmail : "{@" + initiatorEmail + "}";
				initiatorMessage = "\n\nInitiated By : " + initiatorMessage;

				ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", message + initiatorMessage);

				if(isUploadSuccessful)
				{
					String buildId = responseJSON.getJSONArray("details").getJSONObject(0).get("build_id") + "";

					JSONObject data = new JSONObject()
						.put("message_id", context.get("messageID"))
						.put("gitlab_issue_id", context.get("gitlabIssueID"))
						.put("server_repo_name", productName)
						.put("monitor_id", monitorId)
						.put("product_id", context.get("productId"))
						.put("build_id", buildId);

					AppContextHolder.getBean(JobService.class).scheduleJob(TaskEnum.SD_STATUS_POLL_TASK.getTaskName(), data.toString(), DateUtil.ONE_MINUTE_IN_MILLISECOND);
				}
			}
			return ResponseEntity.ok(response);
		}
		catch(AppException ae)
		{
			throw ae;
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Error occurred while uploading build to IDC", e);
			Map<String, Object> response = ApiResponseBuilder.error("API call failed : " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@PostMapping("/zoho/dd-diff")
	public ResponseEntity<Map<String, Object>> generateDDDiff(@RequestPart("old_build_url") String oldBuildUrl, @RequestPart(value = "new_build_url", required = false) String newBuildUrl, @RequestPart(value = "new_build", required = false) MultipartFile newBuildFile)
	{
		try
		{
			Pattern validUrlPattern = Pattern.compile("^https://build(-new)?\\.zohocorp\\.com/zoho/(\\w+)/(\\w+)/(\\w+)/[\\w\\.-]+/(\\w+)\\.zip$");

			if(!validUrlPattern.matcher(oldBuildUrl).matches())
			{
				throw new AppException("Invalid old build URL provided");
			}
			if((Objects.isNull(newBuildFile) || newBuildFile.isEmpty()) && !validUrlPattern.matcher(newBuildUrl).matches())
			{
				throw new AppException("Invalid new build URL provided");
			}
			if(Objects.nonNull(newBuildFile) && !newBuildFile.isEmpty() && !StringUtils.endsWith(oldBuildUrl, newBuildFile.getOriginalFilename()))
			{
				throw new AppException("Invalid new build provided");
			}

			Path tempDir = Files.createTempDirectory("dd-diff-");
			if(Objects.nonNull(newBuildFile) && !newBuildFile.isEmpty())
			{
				Path newBuildPath = tempDir.resolve("new_build.zip");
				newBuildFile.transferTo(newBuildPath);
				newBuildUrl = null;
			}

			ConfigurationEntity configurationEntity = AppContextHolder.getBean(ConfigurationService.class).setValue(tempDir.toString(), new JSONObject().put("status", "PENDING").toString());
			String referenceID = configurationEntity.getId().toString();

			String finalNewBuildUrl = newBuildUrl;
			AppContextHolder.getBean(JobService.class).scheduleJob(() -> DDDiffService.downloadBuildsAndGenerateDiff(oldBuildUrl, finalNewBuildUrl, tempDir, referenceID), DateUtil.ONE_SECOND_IN_MILLISECOND);

			Map<String, Object> response = ApiResponseBuilder.success("DD Diff generation triggered successfully", Map.of("reference_id", referenceID));
			return ResponseEntity.ok(response);
		}
		catch(AppException ae)
		{
			throw ae;
		}
		catch(Exception e)
		{
			Map<String, Object> response = ApiResponseBuilder.error("API call failed : " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@GetMapping("/zoho/dd-diff/{referenceID}/status")
	public ResponseEntity<Map<String, Object>> getDDDiffStatus(@PathVariable("referenceID") String referenceID)
	{
		try
		{
			Optional<ConfigurationEntity> configurationEntityOptional = AppContextHolder.getBean(ConfigurationService.class).get(Long.parseLong(referenceID));
			if(configurationEntityOptional.isEmpty())
			{
				throw new AppException("Invalid reference ID provided");
			}

			JSONObject details = new JSONObject(configurationEntityOptional.get().getCValue());
			Map<String, Object> response = ApiResponseBuilder.success("Status fetched successfully", Map.of("status", details.getString("status"), "diff", details.optString("diff")));
			return ResponseEntity.ok(response);
		}
		catch(AppException ae)
		{
			throw ae;
		}
		catch(Exception e)
		{
			Map<String, Object> response = ApiResponseBuilder.error("API call failed : " + e.getMessage(), 400);
			return ResponseEntity.badRequest().body(response);
		}
	}

	@PostMapping("/zoho/setup-sbi")
	public ResponseEntity<Map<String, Object>> setUpSBIIntegration(@RequestParam("erp_unique_id") String erpUniqueId, @RequestParam("is_csez") boolean isCSEZ) throws Exception
	{
		Function<Integer, JSONObject> getPayload = (webhookNumber) -> {

			String payloadString = null;

			switch(webhookNumber)
			{
				case 1:
					payloadString = "{\n"
						+ "    \"erpUniqID\": \"4XG1911AKLUWP\",\n"
						+ "    \"enquiryRefNumber\": \"TestMock\",\n"
						+ "    \"aggregatorID\": \"1234\",\n"
						+ "    \"corporateId\": \"92212345678\"\n"
						+ "}";
					break;
				case 2:
					payloadString = "{\n"
						+ "    \"erpUniqID\": \"4XG1911AKLUWP\",\n"
						+ "    \"enquiryRefNumber\": \"TestMock\",\n"
						+ "    \"aggregatorID\": \"1234\",\n"
						+ "    \"corpAlias\": \"682500A\",\n"
						+ "    \"corporateAccount\": [\n"
						+ "        {\n"
						+ "            \"accountNumber\": \"00000054051323747\",\n"
						+ "            \"branchCode\": \"23456\"\n"
						+ "        }\n"
						+ "    ],\n"
						+ "    \"txnUserMobile\": {\n"
						+ "        \"mobileNumbersList\": [\n"
						+ "            \"1234567890\",\"1234567891\"\n"
						+ "        ]\n"
						+ "    }\n"
						+ "}";
					break;
				case 3:
					payloadString = "{\n"
						+ "    \"erpUniqID\": \"4XG1911AKLUWP\",\n"
						+ "    \"enquiryRefNumber\": \"TestMock\",\n"
						+ "    \"aggregatorID\": \"1234\",\n"
						+ "    \"corporateToken\": \"dshjbhsdbfvbfd3843572\",\n"
						+ "    \"tokenExpiryDate\": \"31-12-2099\"\n"
						+ "}";
					break;

				case 4:
					payloadString = "{\n"
						+ "    \"erpUniqID\": \"4XG1911AKLUWP\",\n"
						+ "    \"enquiryRefNumber\": \"TestMock\",\n"
						+ "    \"aggregatorID\": \"1234\",\n"
						+ "    \"corporateToken\": \"dshjbhsdbfvbfd3843572\",\n"
						+ "    \"tokenExpiryDate\": \"31-12-2099\",\n"
						+ "    \"tokenRefNumber\": \"test\",\n"
						+ "    \"tokenRevReqNO\": \"test\"\n"
						+ "}";
					break;

			}
			JSONObject payload = new JSONObject(payloadString);
			payload.put("erpUniqID", erpUniqueId);
			return payload;
		};

		CustomBiFunction<String, Integer, String> connect = (endPoint, webhookNumber) -> {
			String url = isCSEZ ? "https://payout.csez.zohocorpin.com" : "https://payout.localzoho.com";
			HttpURLConnection connection = (HttpURLConnection) new URL(url.concat(endPoint)).openConnection();
			connection.setRequestMethod(HttpPost.METHOD_NAME);
			connection.setDoOutput(true);
			connection.setRequestProperty("content-type", "application/json");

			connection.getOutputStream().write(getPayload.apply(webhookNumber).toString().getBytes(StandardCharsets.UTF_8));
			StringWriter stringWriter = new StringWriter();

			InputStream stream = connection.getResponseCode() >= 200 && connection.getResponseCode() <= 299 ? connection.getInputStream() : connection.getErrorStream();
			IOUtils.copy(stream, stringWriter);
			try
			{
				JSONObject response = new JSONObject(stringWriter.toString());
				return new JSONObject(response.getString("data")).getString("validationStatus").equals("Y") ? "Success" : "Failed";
			}
			catch(Exception e)
			{
				return "Failed";
			}
		};

		String data = "validation status : " + connect.apply("/n/sbi/erpcorporateid/validate?account_id=31346739", 1);
		data = data + "\nsync status : " + connect.apply("/n/sbi/corpdetails/sync?account_id=31346739", 2);
		String grantStatus = connect.apply("/n/sbi/corptoken/grant?account_id=31346739", 3);
		data = data + "\ngrant status : " + grantStatus;
		if(grantStatus.equals("Success"))
		{
			data = data + "\nmobile_number : " + "1234567890";
		}

		Map<String, Object> response = ApiResponseBuilder.success("Success", data);
		//System.out.println("revoke response : " + connect.apply("/n/sbi/corptoken/revoke", 4) + "\n");
		return ResponseEntity.ok(response);
	}

	public static String generateISCSignature(String service, String dc) throws Exception
	{
		Set<String> useJwtServices = Arrays.stream(AppProperties.getProperty("security.services.use.jwt").split(",")).map(String::trim).collect(Collectors.toSet());
		if(useJwtServices.contains(service.concat("-").concat(dc)))
		{
			return generateJWTISCSignature(service, dc);
		}
		String encodedPrivateKey = AppProperties.getProperty("security.private.key.".concat(service).concat("-").concat(dc));
		byte[] privateKeyBytes = HEX.decode(encodedPrivateKey.getBytes());
		PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privateKeyBytes));
		String currentTimeStr = String.valueOf(System.currentTimeMillis());
		Signature signature = Signature.getInstance("MD5withRSA");
		signature.initSign(privateKey);
		signature.update(currentTimeStr.getBytes());

		return AppProperties.getProperty("security." + service + ".iam.service.name") + "-" + currentTimeStr + "-" + new String(HEX.encode(signature.sign()));
	}

	public static String generateJWTISCSignature(String service, String dc) throws Exception
	{
		JwtClaims headerClaims = new JwtClaims();
		headerClaims.setClaim("typ", "JWT");
		headerClaims.setClaim("alg", "MD5withRSA");

		JwtClaims payloadClaims = new JwtClaims();
		payloadClaims.setIssuer(AppProperties.getProperty("security." + service + ".iam.service.name"));
		payloadClaims.setSubject(StringUtils.EMPTY);

		NumericDate numericDate = NumericDate.now();
		numericDate.setValue(numericDate.getValueInMillis());
		payloadClaims.setIssuedAt(numericDate);

		payloadClaims.setClaim("client_id", Inet4Address.getLocalHost().getHostAddress());

		String encodedHeader = Base64Url.encode(headerClaims.toJson().getBytes());
		String encodedPayload = Base64Url.encode(payloadClaims.toJson().getBytes());

		String encodedPrivateKey = AppProperties.getProperty("security.private.key.".concat(service).concat("-").concat(dc));
		byte[] privateKeyBytes = HEX.decode(encodedPrivateKey.getBytes());
		PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privateKeyBytes));
		Signature signature = Signature.getInstance("MD5withRSA");
		signature.initSign(privateKey);
		signature.update(encodedHeader.concat(".").concat(encodedPayload).getBytes());

		return encodedHeader + "." + encodedPayload + "." + Base64Url.encode(signature.sign());
	}

	public String doEARDecryption(String serviceName, String dc, String keyLabel, String cipherText, boolean isOEK, boolean isSearchable) throws Exception
	{
		String clientId = AppProperties.getProperty("ear." + serviceName + "-" + dc + "." + "client.id");
		String clientSecret = AppProperties.getProperty("ear." + serviceName + "-" + dc + "." + "client.secret");
		String refreshToken = AppProperties.getProperty("ear." + serviceName + "-" + dc + "." + "refresh.token");

		String tokenUrl = ZohoService.getDomainUrl("accounts", "/oauth/v2/token", dc);
		JSONObject tokenGeneratePayload = new JSONObject()
			.put("client_id", clientId)
			.put("client_secret", clientSecret)
			.put("refresh_token", refreshToken)
			.put("redirect_uri", "ear://")
			.put("url", tokenUrl);

		return doEARDecryption(keyLabel, cipherText, dc, isSearchable, isOEK, tokenGeneratePayload);
	}

	String doEARDecryption(String keyLabel, String cipherText, String dc, boolean isSearchable, boolean isOEK, JSONObject tokenGeneratePayload) throws Exception
	{

		String accessToken = new JSONObject(oAuthService.generateTokens(tokenGeneratePayload.toMap())).getString("access_token");

		String subDomain = dc.equals("csez") || dc.equals("local") ? "encryption" : "keystore";
		String resourceURI = isOEK ? "/kms/getDEK" : "/getKeyIv";
		String earURL = ZohoService.getDomainUrl(subDomain, resourceURI, dc);

		Map<String, String> parametersMap = new HashMap<>();
		parametersMap.put("operation", "0");
		if(isOEK)
		{
			parametersMap.put("org_id", keyLabel);
			parametersMap.put("kms_type", "1");
		}
		else
		{
			byte[] keyTokenHashedBytes = MessageDigest.getInstance("SHA-256").digest(keyLabel.getBytes());
			parametersMap.put("keytoken", new String(HEX.encode(keyTokenHashedBytes)));
		}

		HttpResponse httpResponse = HttpService.makeNetworkCallStatic(new HttpContext(earURL, "POST").setHeadersMap(Map.of("Authorization", "Bearer " + accessToken)).setParametersMap(parametersMap));

		JSONObject response = new JSONObject(httpResponse.getStringResponse());
		return doEARDecryption(cipherText, response.getString("key"), response.getString("iv"), isSearchable);
	}

	static String doEARDecryption(String cipherText, String key, String iv, boolean isSearchable) throws Exception
	{
		iv = isSearchable ? iv : cipherText.substring(0, 32);
		cipherText = isSearchable ? cipherText : cipherText.substring(32);

		SecretKeySpec secretKeySpec = new SecretKeySpec(HEX.decode(key.getBytes()), "AES");
		IvParameterSpec ivParameterSpec = new IvParameterSpec(HEX.decode(iv.getBytes()));

		Cipher decryptCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
		decryptCipher.init(2, secretKeySpec, ivParameterSpec);

		byte[] decryptedDataBytes = decryptCipher.doFinal(HEX.decode(cipherText.getBytes()));
		return new String(decryptedDataBytes);
	}

}
