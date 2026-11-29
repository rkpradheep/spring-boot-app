package com.server.zoho.product;

import com.server.zoho.IntegService;
import com.server.zoho.ProductConfig;
import com.server.zoho.ZohoService;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

public final class ProductRegistry
{
	private ProductRegistry() { }

	public static ProductConfig byRepoName(String repoName)
	{
		ProductConfig pc = IntegService.getProductConfig(repoName);
		if(pc == null)
		{
			throw new IllegalArgumentException("Unknown product repo: " + repoName);
		}
		return pc;
	}

	public static Optional<ProductConfig> findByRepoName(String repoName)
	{
		return Optional.ofNullable(IntegService.getProductConfig(repoName));
	}

	@SuppressWarnings("unchecked")
	public static Map<String, ProductConfig> all()
	{
		Object m = ZohoService.getMetaConfig("PRODUCT_CONFIGS");
		return m != null ? (Map<String, ProductConfig>) m : Collections.emptyMap();
	}

	public static List<ProductConfig> byGroup(String groupName)
	{
		return all().values().stream()
			.filter(pc -> pc.getBehavior() != null && Objects.equals(groupName, pc.getBehavior().getProductGroup()))
			.collect(Collectors.toList());
	}

	public static Optional<ProductConfig> bySdProductName(String sdProductName)
	{
		return all().values().stream()
			.filter(pc -> pc.getSd() != null
				&& (Objects.equals(sdProductName, pc.getSd().getProductName())
					|| Objects.equals(sdProductName, pc.getSd().getMigrationProductName())))
			.findFirst();
	}

	public static Optional<ProductConfig> byProductId(String productId)
	{
		return Optional.ofNullable(IntegService.getProductConfigForID(productId));
	}
}
