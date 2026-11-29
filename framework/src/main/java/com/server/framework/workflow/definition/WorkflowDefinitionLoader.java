package com.server.framework.workflow.definition;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.ConstructorArgumentValues;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

@Component
public class WorkflowDefinitionLoader implements BeanDefinitionRegistryPostProcessor
{
	private static final Logger LOGGER = Logger.getLogger(WorkflowDefinitionLoader.class.getName());
	private static final String CLASSPATH_PATTERN = "classpath*:workflows/*.yml";

	@Override
	public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException
	{
		try
		{
			PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
			Resource[] resources = resolver.getResources(CLASSPATH_PATTERN);

			for(Resource resource : resources)
			{
				Map<String, Object> yaml;
				try(InputStream in = resource.getInputStream())
				{
					yaml = new Yaml().load(in);
				}
				if(yaml == null)
				{
					LOGGER.warning("Empty workflow definition: " + resource.getFilename());
					continue;
				}
				Object name = yaml.get("name");
				if(name == null)
				{
					LOGGER.warning("Workflow definition missing 'name' in " + resource.getFilename());
					continue;
				}

				GenericBeanDefinition bd = new GenericBeanDefinition();
				bd.setBeanClass(YamlWorkflowDefinition.class);
				bd.setAutowireMode(AbstractBeanDefinition.AUTOWIRE_NO);
				ConstructorArgumentValues args = new ConstructorArgumentValues();
				args.addGenericArgumentValue(yaml);
				bd.setConstructorArgumentValues(args);
				bd.setAutowireCandidate(true);

				String beanName = "wfdef_" + name;
				registry.registerBeanDefinition(beanName, bd);
				LOGGER.info("Registered workflow definition bean: " + beanName + " from " + resource.getFilename());
			}
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Failed to load workflow definitions from classpath", e);
		}
	}

	@Override
	public void postProcessBeanFactory(org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory) throws BeansException
	{
	}
}
