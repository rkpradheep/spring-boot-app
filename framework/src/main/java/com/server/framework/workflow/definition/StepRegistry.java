package com.server.framework.workflow.definition;

import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

@Component
public class StepRegistry
{
	@Autowired
	private ApplicationContext applicationContext;

	public WorkflowStep resolve(String actionBeanName)
	{
		if(actionBeanName == null || actionBeanName.isBlank())
		{
			throw new IllegalArgumentException("Step action bean name is required");
		}
		try
		{
			return applicationContext.getBean(actionBeanName, WorkflowStep.class);
		}
		catch(NoSuchBeanDefinitionException e)
		{
			throw new IllegalStateException("No WorkflowStep bean named '" + actionBeanName + "' is registered", e);
		}
	}
}
