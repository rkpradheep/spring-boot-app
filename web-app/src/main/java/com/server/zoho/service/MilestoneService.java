package com.server.zoho.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.server.framework.common.AppProperties;
import com.server.framework.common.DateUtil;
import com.server.framework.error.AppException;
import com.server.zoho.IntegService;
import com.server.zoho.ProductConfig;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class MilestoneService
{

	private static final Logger LOGGER = Logger.getLogger(MilestoneService.class.getName());

	@Autowired
	private RestTemplate restTemplate;

	private final ObjectMapper objectMapper = new ObjectMapper();

	public MilestoneResult moveBuildToMilestone(Long buildId, String productName)
	{
		ProductConfig pc = IntegService.getProductConfig(productName);
		return moveBuildToMilestone(buildId, productName, pc != null ? pc.getBranch() : null);
	}

	public MilestoneResult moveBuildToMilestone(Long buildId, String productName, String branchName)
	{
		try
		{
			LOGGER.info("Starting milestone creation for build ID: " + buildId + ", product: " + productName + ", branch: " + branchName);

			ProductConfig productConfig = IntegService.getProductConfig(productName);
			if(productConfig == null)
			{
				return new MilestoneResult(false, "Product mapping not found for: " + productName);
			}

			String productId = productConfig.getId();
			if(StringUtils.isBlank(branchName))
			{
				branchName = productConfig.getBranch();
			}

			LOGGER.info("Product ID: " + productId + ", Branch: " + branchName);

			String previousMilestone = getPreviousMilestoneVersion(productId, branchName);
			String newMilestone;

			if(previousMilestone != null)
			{
				LOGGER.info("Previous milestone on branch '" + branchName + "': " + previousMilestone);
				newMilestone = calculateNewMilestoneVersion(previousMilestone, branchName);
			}
			else if(!"master".equals(branchName))
			{
				// No milestone yet on this branch — bootstrap from master's latest + "-alpha1".
				String masterLatest = getPreviousMilestoneVersion(productId, "master");
				if(masterLatest == null)
				{
					return new MilestoneResult(false, "No previous milestone found for " + productName + " on branch '" + branchName + "' or master");
				}
				LOGGER.info("No milestone on branch '" + branchName + "'; using master latest " + masterLatest + " + -alpha1");
				newMilestone = appendAlpha1(masterLatest);
			}
			else
			{
				return new MilestoneResult(false, "Could not find previous milestone for product: " + productName);
			}

			LOGGER.info("New milestone: " + newMilestone);

			String finalMilestone = null;
			for(int i = 0; i < 10; i++)
			{
				try
				{
					finalMilestone = moveMilestoneToNewerBuild(buildId, newMilestone);
					break;
				}
				catch(AppException e)
				{
					if(StringUtils.contains(e.getMessage(), "already exists in buildlog table"))
					{
						newMilestone = calculateNewMilestoneVersion(newMilestone, branchName);
						LOGGER.info("Already exists so retrying with New milestone: " + newMilestone);
						continue;
					}
					if(!StringUtils.contains(e.getMessage().toLowerCase(), "Hacksaw Report Not Found".toLowerCase()) && !StringUtils.contains(e.getMessage().toLowerCase(), "Hacksaw Report has blocking issues".toLowerCase()))
					{
						LOGGER.log(Level.SEVERE, "Attempt " + (i + 1) + " failed to move milestone: ", e);
						throw e;
					}
					try
					{
						TimeUnit.MINUTES.sleep(1);
					}
					catch(InterruptedException ie)
					{}
				}
			}


			return new MilestoneResult(true, "Milestone created successfully: " + finalMilestone, finalMilestone);

		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Error creating milestone: ", e);
			return new MilestoneResult(false, "Error creating milestone: " + e.getMessage());
		}
	}

	public ChannelMappingResult mapMilestoneToChannel(Long buildId, String milestoneVersion, String productName)
	{
		return mapMilestoneToChannel(buildId, milestoneVersion, productName, null);
	}

	public ChannelMappingResult mapMilestoneToChannel(Long buildId, String milestoneVersion, String productName, String channelNameOverride)
	{
		try
		{
			LOGGER.info("Starting channel mapping for build ID: " + buildId + ", milestone: " + milestoneVersion + ", product: " + productName);

			ProductConfig productConfig = IntegService.getProductConfig(productName);
			if(productConfig == null)
			{
				return new ChannelMappingResult(false, "Product mapping not found for: " + productName);
			}

			String productId = productConfig.getId();
			String channelName = StringUtils.defaultIfBlank(channelNameOverride, productConfig.getChannel());

			LOGGER.info("Product ID: " + productId + ", Channel: " + channelName);

			Map<String, Object> payload = createChannelMappingPayload(productId, channelName, buildId);

			String apiUrl = AppProperties.getProperty("zoho.build.api.url") + "/api/v1/buildlinks";
			String apiToken = AppProperties.getProperty("zoho.build.api.token");

			HttpHeaders headers = new HttpHeaders();
			headers.setContentType(MediaType.APPLICATION_JSON);
			headers.set("PRIVATE-TOKEN", apiToken);

			HttpEntity<String> requestEntity = new HttpEntity<>(objectMapper.writeValueAsString(payload), headers);

			LOGGER.info("Making API call to: " + apiUrl);
			LOGGER.info("Payload: " + objectMapper.writeValueAsString(payload));

			ResponseEntity<String> response = restTemplate.exchange(apiUrl, HttpMethod.POST, requestEntity, String.class);

			LOGGER.info("Channel mapping API response: " + response.getBody());

			if(response.getStatusCode() == HttpStatus.CREATED)
			{
				JsonNode responseJson = objectMapper.readTree(response.getBody());

				if(responseJson.has("message") && !responseJson.get("message").isNull())
				{
					return new ChannelMappingResult(false, responseJson.get("message").asText());
				}

				if(responseJson.has("meta") && responseJson.get("meta").has("status"))
				{
					String status = responseJson.get("meta").get("status").asText();
					if("Success".equals(status))
					{
						String channelUrl = "";
						if(responseJson.has("buildlinks") && responseJson.get("buildlinks").has("url"))
						{
							channelUrl = responseJson.get("buildlinks").get("url").asText();
						}

						String message = responseJson.get("meta").get("message").asText().replaceAll("\\.", "") +
							" for " + milestoneVersion + "\n\n[Channel URL](" + channelUrl + ")";

						return new ChannelMappingResult(true, message, channelUrl);
					}
					else
					{
						return new ChannelMappingResult(false, responseJson.get("meta").get("message").asText());
					}
				}
			}

			return new ChannelMappingResult(false, "Unexpected response from channel mapping API");

		}
		catch(Exception e)
		{
			LOGGER.severe("Error mapping milestone to channel: " + e.getMessage());
			LOGGER.log(java.util.logging.Level.SEVERE, "Exception in mapMilestoneToChannel", e);
			return new ChannelMappingResult(false, "Error mapping milestone to channel: " + e.getMessage());
		}
	}

	private String getPreviousMilestoneVersion(String productId, String branchName)
	{
		try
		{
			String apiUrl = AppProperties.getProperty("zoho.build.api.url") +
				"/api/v1/buildlogs?product_id=" + productId +
				"&availability=M&status=Success&per_page=1&checkout_label=" + branchName;
			String apiToken = AppProperties.getProperty("zoho.build.api.token");

			HttpHeaders headers = new HttpHeaders();
			headers.set("PRIVATE-TOKEN", apiToken);

			HttpEntity<String> requestEntity = new HttpEntity<>(headers);

			ResponseEntity<String> response = restTemplate.exchange(
				apiUrl, HttpMethod.GET, requestEntity, String.class);

			if(response.getStatusCode() == HttpStatus.OK)
			{
				JsonNode responseJson = objectMapper.readTree(response.getBody());

				if(responseJson.has("buildlogs") && responseJson.get("buildlogs").size() == 1)
				{
					return responseJson.get("buildlogs").get(0).get("release_version").asText();
				}
			}

			return null;

		}
		catch(Exception e)
		{
			LOGGER.severe("Error getting previous milestone version: " + e.getMessage());
			return null;
		}
	}

	private static final Pattern MILESTONE_PATTERN = Pattern.compile("^(\\w+)_(\\d+)\\.(\\d+)\\.(\\d+)(?:-(alpha|beta)(\\d+))?$");

	/**
	 * master → bump alphabeta if present, else bump patch (preserves legacy production-cut behavior).
	 * non-master branches → always end with -alphaN (bump if present, else add -alpha1).
	 */
	private String calculateNewMilestoneVersion(String previousMilestone, String branchName)
	{
		Matcher m = MILESTONE_PATTERN.matcher(previousMilestone);
		if(!m.matches())
		{
			LOGGER.warning("Unable to parse milestone '" + previousMilestone + "'; appending -alpha1");
			return previousMilestone + "-alpha1";
		}
		String base = m.group(1) + "_" + m.group(2) + "." + m.group(3) + "." + m.group(4);
		String alphaBeta = m.group(5);
		String alphaBetaVersion = m.group(6);
		LOGGER.info("Parsed milestone - base: " + base + ", alpha/beta: " + alphaBeta + alphaBetaVersion);

		if(StringUtils.isNotEmpty(alphaBetaVersion))
		{
			return base + "-" + alphaBeta + (Integer.parseInt(alphaBetaVersion) + 1);
		}

		if("master".equals(branchName))
		{
			int patch = Integer.parseInt(m.group(4));
			return m.group(1) + "_" + m.group(2) + "." + m.group(3) + "." + (patch + 1);
		}

		// non-master branch with no alphabeta suffix yet — start alpha chain
		return base + "-alpha1";
	}

	private String appendAlpha1(String masterMilestone)
	{
		Matcher m = MILESTONE_PATTERN.matcher(masterMilestone);
		if(!m.matches())
		{
			return masterMilestone + "-alpha1";
		}
		String base = m.group(1) + "_" + m.group(2) + "." + m.group(3) + "." + m.group(4);
		return base + "-alpha1";
	}

	private String moveMilestoneToNewerBuild(Long buildLogId, String newMilestone) throws Exception
	{
		Map<String, Object> payload = new HashMap<>();
		Map<String, Object> movedDetail = new HashMap<>();

		movedDetail.put("location", newMilestone);
		movedDetail.put("comment", DateUtil.getFormattedCurrentTime("'Master Build' dd MMMM yyyy").toUpperCase());
		movedDetail.put("release_type", "MAJOR_OR_MINOR");
		movedDetail.put("buildlog_id", buildLogId);

		payload.put("movedDetail", movedDetail);

		String apiUrl = AppProperties.getProperty("zoho.build.api.url") + "/api/v1/moved_details";
		String apiToken = AppProperties.getProperty("zoho.build.api.token");

		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_JSON);
		headers.set("PRIVATE-TOKEN", apiToken);

		HttpEntity<String> requestEntity = new HttpEntity<>(objectMapper.writeValueAsString(payload), headers);

		ResponseEntity<String> response = restTemplate.exchange(
			apiUrl, HttpMethod.POST, requestEntity, String.class);

		LOGGER.info("Move Milestone Response : " + response.getBody());

		String message = null;

		if(response.getStatusCode() == HttpStatus.CREATED)
		{
			JsonNode responseJson = objectMapper.readTree(response.getBody());

			if(responseJson.has("meta") && ((message = responseJson.get("meta").get("message").asText().toLowerCase()).contains("move Successfully".toLowerCase())))
			{
				LOGGER.info("Milestone moved successfully");
				return newMilestone;
			}
		}

		LOGGER.warning("Failed to move milestone");
		throw new AppException("Failed to move milestone : " + message);

	}

	private Map<String, Object> createChannelMappingPayload(String productId, String channelName, Long buildId)
	{
		Map<String, Object> payload = new HashMap<>();
		Map<String, Object> movedDetails = new HashMap<>();

		movedDetails.put("remove_bld_mappings", false);
		movedDetails.put("is_active", true);
		movedDetails.put("product_id", productId);
		movedDetails.put("link", channelName);
		movedDetails.put("buildlog_id", buildId);

		payload.put("moved_details", movedDetails);

		return payload;
	}

	public static class MilestoneResult
	{
		private final boolean success;
		private final String message;
		private final String milestoneVersion;

		public MilestoneResult(boolean success, String message)
		{
			this.success = success;
			this.message = message;
			this.milestoneVersion = null;
		}

		public MilestoneResult(boolean success, String message, String milestoneVersion)
		{
			this.success = success;
			this.message = message;
			this.milestoneVersion = milestoneVersion;
		}

		public boolean isSuccess()
		{
			return success;
		}

		public String getMessage()
		{
			return message;
		}

		public String getMilestoneVersion()
		{
			return milestoneVersion;
		}
	}

	public static class ChannelMappingResult
	{
		private final boolean success;
		private final String message;
		private final String channelUrl;

		public ChannelMappingResult(boolean success, String message)
		{
			this.success = success;
			this.message = message;
			this.channelUrl = null;
		}

		public ChannelMappingResult(boolean success, String message, String channelUrl)
		{
			this.success = success;
			this.message = message;
			this.channelUrl = channelUrl;
		}

		public boolean isSuccess()
		{
			return success;
		}

		public String getMessage()
		{
			return message;
		}

		public String getChannelUrl()
		{
			return channelUrl;
		}
	}
}
