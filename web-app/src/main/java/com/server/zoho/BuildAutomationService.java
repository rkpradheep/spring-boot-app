package com.server.zoho;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.server.framework.common.CommonService;
import com.server.framework.error.AppException;
import com.server.framework.http.HttpService;
import com.server.framework.security.SecurityFilter;
import com.server.zoho.controller.BuildWorkflowController;
import com.server.zoho.product.ProductRegistry;
import com.server.zoho.workflow.model.ProductBuildOptions;

@Service
public class BuildAutomationService
{
	private static final Logger LOGGER = Logger.getLogger(BuildAutomationService.class.getName());

	@Autowired
	HttpService httpService;

	@Autowired
	IntegService integService;

	@Autowired
	BuildWorkflowController buildWorkflowController;

	public Set<String> startBuildAutomation(String groupName, boolean isMigrationRequired, boolean isDestructiveChange, String migrationLabel) throws Exception
	{
		ProductConfig primaryServerRepo = ProductRegistry.byGroup(groupName).stream()
			.filter(ProductConfig::isServerRepo)
			.findFirst()
			.orElseThrow(() -> new AppException("No server repo configured for group: " + groupName));

		String serverRepoName = primaryServerRepo.getProductName();

		@SuppressWarnings("unchecked")
		List<String> allProductsInGroup = new ArrayList<>((List<String>) Objects.requireNonNull(ZohoService.getMetaConfig(toMetaKey(groupName)), "No products list for group: " + groupName));
		allProductsInGroup.remove(serverRepoName);

		Set<String> productsForBuild = new HashSet<>(ZohoService.getProductsForBuildInitiation(allProductsInGroup));

		if(productsForBuild.isEmpty() && hasServerRepoChanges(groupName))
		{
			productsForBuild.add(serverRepoName);
		}

		if(productsForBuild.isEmpty())
		{
			String initiatorEmail = ZohoService.getCurrentUserEmail();
			String initiatorMessage = StringUtils.equals(initiatorEmail, "SCHEDULER") ? initiatorEmail : "{@" + initiatorEmail + "}";
			initiatorMessage = "\n\nInitiated By : " + initiatorMessage;
			ZohoService.postMessageToChannel(CommonService.getDefaultChannelUrl(), "Build cannot be initiated since no products qualified for build." + initiatorMessage);
			LOGGER.info("Build Automation: No products found for build (group=" + groupName + ")");
			return productsForBuild;
		}

		productsForBuild.add(serverRepoName);

		Map<String, ProductBuildOptions> productOptions = new HashMap<>();
		for(String productName : productsForBuild)
		{
			ProductBuildOptions options = new ProductBuildOptions();
			options.setEnableChannelMapping(!productName.equals(serverRepoName));
			productOptions.put(productName, options);
		}

		BuildWorkflowController.BuildWorkflowRequest req = new BuildWorkflowController.BuildWorkflowRequest();
		req.setProductNames(productsForBuild);
		req.setMigrationRequired(isMigrationRequired);
		req.setDestructiveChange(isDestructiveChange);
		req.setMigrationLabel(migrationLabel);
		req.setProductOptions(productOptions);

		buildWorkflowController.startBuildWorkflow(req);

		return productsForBuild;
	}

	private static String toMetaKey(String groupName)
	{
		return groupName.toUpperCase();
	}

	private boolean hasServerRepoChanges(String groupName) throws Exception
	{
		switch(groupName)
		{
			case "payout_products":
				return !ZohoService.generatePayoutChangSetsFromIDC().isEmpty();
			case "zpaytpap_products":
				return !ZohoService.generateZPayTPAPChangSetsFromLocal().isEmpty();
			default:
				return false;
		}
	}
}
