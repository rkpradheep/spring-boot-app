package com.server.zoho.workflow.steps;

import com.server.framework.common.CommonService;
import com.server.framework.workflow.definition.WorkflowStep;
import com.server.zoho.BuildResponse;
import com.server.zoho.DDDiffService;
import com.server.zoho.IntegService;
import com.server.zoho.ProductConfig;
import com.server.zoho.ZohoService;
import com.server.zoho.entity.BuildProductEntity;
import com.server.zoho.service.BuildProductService;
import com.server.zoho.service.MilestoneService;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.zoho.workflow.model.BuildEventType;
import com.server.zoho.workflow.model.ProductBuildOptions;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

@Component
public class MilestoneCreationStep extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(MilestoneCreationStep.class.getName());
	@Autowired
	private MilestoneService milestoneService;

	@Autowired
	private BuildProductService buildProductService;

	@Autowired
	private IntegService integService;

	public MilestoneCreationStep()
	{
		super();
		setName("Milestone Creation");
		setDescription("Creates a milestone for the completed build by calling the Zoho milestone API");
		setType(StepType.ACTION);
		setTimeoutSeconds(120);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	@Override
	public WorkflowEvent execute(WorkflowInstance instance)
	{
		@SuppressWarnings("unchecked")
		Map<String, Object> context = (Map<String, Object>) instance.getContext();
		Long productId = (Long) context.get("productId");
		Long buildId = Long.parseLong(instance.getVariable("buildId"));

		Optional<BuildProductEntity> productOpt = buildProductService.getById(productId);
		BuildProductEntity product = productOpt.get();
		ProductConfig productConfig = IntegService.getProductConfig(product.getProductName());

		ProductBuildOptions options = ProductBuildOptions.fromContext(context, product.getProductName());
		// Non-server products only run milestone when channel mapping is requested (channel needs a milestone to map to).
		// Server products always need a milestone because the SD steps downstream read milestoneVersion.
		if(!productConfig.isServerRepo() && !options.isEnableChannelMapping())
		{
			LOGGER.info("Skipping milestone creation for product " + product.getProductName() + " (channel mapping not requested)");
			instance.setVariable("productName", product.getProductName());
			return new WorkflowEvent(BuildEventType.MILESTONE_SKIPPED, Map.of("message", "Milestone creation skipped", "productName", product.getProductName()));
		}

		try
		{
			BuildResponse buildResponse = integService.checkBuildStatus(buildId);
			String releaseVersion = buildResponse.getReleaseVersion();

			if(StringUtils.isEmpty(releaseVersion))
			{
				if(productConfig.getBehavior() != null && productConfig.getBehavior().isPreMilestoneSleepEnabled())
				{
					try
					{
						TimeUnit.MINUTES.sleep(2);
					}
					catch(InterruptedException e)
					{
						LOGGER.log(Level.SEVERE, "Exception occurred", e);
					}
				}
				String branchForMilestone = StringUtils.defaultIfBlank(options.getBranchName(), productConfig.getBranch());
				MilestoneService.MilestoneResult result = milestoneService.moveBuildToMilestone(buildId, product.getProductName(), branchForMilestone);
				if(result.isSuccess() && result.getMilestoneVersion() != null)
				{
					ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", "*[ " + product.getProductName() + " ]* COMPLETED\n\nMilestone Version: " + result.getMilestoneVersion());
					//ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", "*[ " + productOpt.get().getProductName() + " ]* Milestone created ( " + result.getMilestoneVersion() + " )");
					releaseVersion = result.getMilestoneVersion();
					if(productConfig.isServerRepo())
					{
						String buildURL = ZohoService.getBuildURLForMilestone(productConfig.getProductName(), releaseVersion, branchForMilestone);
						integService.triggerHacksaw(buildURL);
						DDDiffService.generateDDDiffForMilestoneAndPostToChat(productConfig.getProductName(), releaseVersion, context, buildURL);
					}
				}
				else
				{
					ZohoService.sendRetryBuildWorkflowMessage(context, "*[ " + productOpt.get().getProductName() + " ]* Milestone Failed");
					return new WorkflowEvent(com.server.framework.workflow.definition.WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", result.getMessage()));
				}
			}
			else
			{
				ZohoService.createOrSendMessageToThread(CommonService.getDefaultChannelUrl(), context, "MASTER BUILD", "*[ " + productOpt.get().getProductName() + " ]* Milestone Already Available( " + releaseVersion + " )");
				LOGGER.info("Milestone already available. Using release version from build response: " + releaseVersion);
			}

			buildProductService.markMilestoneCreated(product, releaseVersion);
			instance.setVariable("milestoneVersion", releaseVersion);
			instance.setVariable("productName", product.getProductName());

			// Server products run through the product's SD pipeline; non-server products go to channel mapping.
			// Each per-product workflow YAML routes MILESTONE_CREATED to its own first SD stage.
			BuildEventType next = productConfig.isServerRepo() ? BuildEventType.MILESTONE_CREATED : BuildEventType.CHANNEL_MAPPING;
			return new WorkflowEvent(next, Map.of("milestoneVersion", releaseVersion, "productName", product.getProductName()));

		}
		catch(Exception e)
		{
			buildProductService.markMilestoneFailed(productOpt.orElse(null), e.getMessage());
			ZohoService.sendRetryBuildWorkflowMessage(context, "*[ " + productOpt.get().getProductName() + " ]* Milestone Failed");
			return new WorkflowEvent(com.server.framework.workflow.definition.WorkFlowCommonEventType.WORKFLOW_FAILED, Map.of("error", "Milestone creation failed: " + e.getMessage()));
		}
	}
}
