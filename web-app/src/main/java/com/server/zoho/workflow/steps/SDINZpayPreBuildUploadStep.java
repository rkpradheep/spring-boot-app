package com.server.zoho.workflow.steps;

import com.server.framework.workflow.definition.WorkflowStep;
import com.server.framework.workflow.model.WorkflowEvent;
import com.server.framework.workflow.model.WorkflowInstance;
import com.server.zoho.workflow.model.BuildEventType;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.logging.Logger;

/**
 * TPAP INZPAY-stage pre-step. Currently a no-op — immediately emits SD_IN_PAY_BUILD_UPLOAD
 * so the flow proceeds to {@link SDINPayBuildUploadStep}.
 * Will own ZPay-side preparation logic once that's defined.
 */
@Component
public class SDINZpayPreBuildUploadStep extends WorkflowStep
{
	private static final Logger LOGGER = Logger.getLogger(SDINZpayPreBuildUploadStep.class.getName());

	public SDINZpayPreBuildUploadStep()
	{
		super();
		setName("SD INZPAY Pre Build Upload");
		setDescription("TPAP INZPAY-stage pre step (no-op for now)");
		setType(StepType.ACTION);
		setTimeoutSeconds(10);
		setMaxRetries(0);
		setActionClass(this.getClass().getSimpleName());
	}

	@Override
	public WorkflowEvent execute(WorkflowInstance instance)
	{
		LOGGER.info("SD INZPAY Pre Build Upload — no-op; advancing to SD_IN_PAY_BUILD_UPLOAD");
		return new WorkflowEvent(BuildEventType.SD_IN_PAY_BUILD_UPLOAD, Map.of("message", "INZPAY pre step skipped (no-op)"));
	}
}
