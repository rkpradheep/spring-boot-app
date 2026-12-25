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
import org.json.JSONObject;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jose4j.base64url.Base64Url;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
import com.server.framework.security.SecurityFilter;
import com.server.framework.security.SecurityUtil;
import com.server.framework.service.ConfigurationService;
import com.server.framework.service.JobService;
import com.server.framework.service.OAuthService;
import com.server.framework.builder.ApiResponseBuilder;
import com.server.zoho.product.ProductRegistry;

@RestController
@RequestMapping("/api/v1")
public class ZohoController
{

	private static final Hex HEX = new Hex();
	@Autowired
	private OAuthService oAuthService;

	@Autowired
	private BuildAutomationService buildAutomationService;

	private static final Logger LOGGER = Logger.getLogger(ZohoController.class.getName());

	// Migration init/confirm are handled by MigrationInitStepBase + MigrationPollStepBase (per-stage subclasses) driven by
	//   POST /api/v1/zoho/workflow/instances/{workflowId}/resume?event=INITIATE_MIGRATION
	//                                                              | CONTINUE_MIGRATION
	//                                                              | ABORT_MIGRATION
	// The old /zoho/migration/initiate and /zoho/migration/confirm endpoints have been removed.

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

	@GetMapping("/zoho/current-user")
	public ResponseEntity<Map<String, Object>> getCurrentUser() throws Exception
	{
		String email = ZohoService.getCurrentUserEmail();
		String zuid = ZohoService.getCurrentUserZuid();
		Map<String, Object> body = new HashMap<>();
		body.put("email", email);
		body.put("zuid", zuid);
		body.put("profileImageUrl", StringUtils.isNotEmpty(zuid)
			? "https://contacts.zoho.in/file?t=user&ID=" + zuid + "&fs=thumb"
			: null);
		return ResponseEntity.ok(body);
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
	public ResponseEntity<Map<String, Object>> triggerPayoutBuild(@RequestParam(name = "is_migration_required", required = false, defaultValue = "false") boolean isMigrationRequired, @RequestParam(name = "is_destructive_change", required = false, defaultValue = "false") boolean isDestructiveChange, @RequestParam(name = "migration_label", required = false, defaultValue = "") String migrationLabel) throws Exception
	{
		return triggerBuild("payout_products", isMigrationRequired, isDestructiveChange, migrationLabel);
	}

	@PostMapping("/zoho/zpaytpap/trigger-build")
	public ResponseEntity<Map<String, Object>> triggerZPayTPAPBuild(@RequestParam(name = "is_migration_required", required = false, defaultValue = "false") boolean isMigrationRequired, @RequestParam(name = "is_destructive_change", required = false, defaultValue = "false") boolean isDestructiveChange, @RequestParam(name = "migration_label", required = false, defaultValue = "") String migrationLabel) throws Exception
	{
		return triggerBuild("zpaytpap_products", isMigrationRequired, isDestructiveChange, migrationLabel);
	}

	@PostMapping("/zoho/trigger-build")
	public ResponseEntity<Map<String, Object>> triggerBuild(@RequestParam("group") String groupName, @RequestParam(name = "is_migration_required", required = false, defaultValue = "false") boolean isMigrationRequired, @RequestParam(name = "is_destructive_change", required = false, defaultValue = "false") boolean isDestructiveChange, @RequestParam(name = "migration_label", required = false, defaultValue = "") String migrationLabel) throws Exception
	{
		String oldUserTL = SecurityUtil.getZohoCurrentUser();
		try
		{
			String currentUser = ZohoService.getCurrentUserEmail();
			Thread worker = new Thread(() -> {
				try
				{
					SecurityUtil.setZohoCurrentUser(currentUser);
					Set<String> productsQualifiedForBuild = buildAutomationService.startBuildAutomation(groupName, isMigrationRequired, isDestructiveChange, migrationLabel);
					if(productsQualifiedForBuild.isEmpty())
					{
						LOGGER.info("Async build trigger: no products qualified for group=" + groupName);
					}
					else
					{
						LOGGER.info("Async build trigger: scheduled workflow for group=" + groupName + ", products=" + productsQualifiedForBuild);
					}
				}
				catch(Exception e)
				{
					LOGGER.log(Level.SEVERE, "Async build automation failed for group " + groupName, e);
				}
			}, "build-auto-" + groupName);
			worker.setDaemon(true);
			worker.start();
		}
		finally
		{
			SecurityUtil.setZohoCurrentUser(oldUserTL);
		}

		Map<String, Object> response = ApiResponseBuilder.success("Build initiation accepted", Map.of("group", groupName, "async", true));
		return ResponseEntity.ok(response);
	}

	@GetMapping("/zoho/products/metadata")
	public ResponseEntity<Map<String, Object>> getProductsMetadata()
	{
		try
		{
			@SuppressWarnings("unchecked")
			Map<String, List<String>> groupMembership = (Map<String, List<String>>) ZohoService.getMetaConfig("PRODUCT_GROUPS");
			if(groupMembership == null)
				groupMembership = java.util.Collections.emptyMap();
			final Map<String, List<String>> groups = groupMembership;

			Map<String, ProductConfig> all = ProductRegistry.all();
			List<Map<String, Object>> products = all.values().stream()
				.sorted(Comparator.comparingInt(ProductConfig::getOrder))
				.map(pc -> {
					String group = groups.entrySet().stream()
						.filter(e -> e.getValue() != null && e.getValue().contains(pc.getProductName()))
						.map(Map.Entry::getKey)
						.findFirst()
						.orElse(null);
					if(group == null)
						return null;

					Map<String, Object> entry = new HashMap<>();
					entry.put("name", pc.getProductName());
					entry.put("group", group);
					entry.put("isServerRepo", pc.isServerRepo());
					entry.put("order", pc.getOrder());
					entry.put("branch", pc.getBranch());
					return entry;
				})
				.filter(Objects::nonNull)
				.collect(Collectors.toList());

			Map<String, String> groupLabels = new LinkedHashMap<>();
			groups.keySet().forEach(g -> groupLabels.put(g, prettifyGroupLabel(g)));
			for(Map<String, Object> p : products)
			{
				String g = (String) p.get("group");
				if(g != null && !groupLabels.containsKey(g))
				{
					groupLabels.put(g, prettifyGroupLabel(g));
				}
			}

			Map<String, Object> data = new LinkedHashMap<>();
			data.put("products", products);
			data.put("groups", groupLabels);
			return ResponseEntity.ok(ApiResponseBuilder.success("Products metadata", data));
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Failed to fetch products metadata", e);
			return ResponseEntity.badRequest().body(ApiResponseBuilder.error("Failed to fetch products metadata: " + e.getMessage(), 500));
		}
	}

	private static String prettifyGroupLabel(String group)
	{
		if(group == null)
			return "Other";
		String base = group.endsWith("_products") ? group.substring(0, group.length() - "_products".length()) : group;
		return Arrays.stream(base.split("[_\\s]+"))
			.filter(s -> !s.isBlank())
			.map(s -> Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase())
			.collect(Collectors.joining(" "));
	}

	// /zoho/payout/upload-to-idc removed — replaced by the IN-stage flow in build_workflow.yml
	// (users click "Move To IN" → POST /instances/<ref>/resume?event=MOVE_TO_IN).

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

	@GetMapping("/zoho/sd/kill-build")
	public ResponseEntity<Map<String, Object>> sdKillBuild(@RequestParam("build_id") long buildId)
	{
		try
		{
			String killBuildApiUrl = AppProperties.getProperty("zoho.sd.kill.build.api.url");
			String fullUrl = killBuildApiUrl + "?build_id=" + buildId + ",0&status=killed";

			HttpContext httpContext = new HttpContext(fullUrl, "GET");
			httpContext.setHeader("Authorization", ZohoService.getSDAccessToken());

			HttpResponse httpResponse = AppContextHolder.getBean(HttpService.class).makeNetworkCall(httpContext);
			String responseBody = httpResponse.getStringResponse();

			Object data;
			try
			{
				data = new JSONObject(responseBody).toMap();
			}
			catch(Exception ex)
			{
				data = responseBody;
			}

			Map<String, Object> response = ApiResponseBuilder.success("SD kill build response", data);
			return ResponseEntity.ok(response);
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Failed to kill SD build", e);
			Map<String, Object> response = ApiResponseBuilder.error("Failed to kill SD build: " + e.getMessage(), 400);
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
