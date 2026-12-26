package com.server.framework.service;

import com.server.framework.entity.HttpLogEntity;
import com.server.framework.repository.HttpLogRepository;
import com.server.framework.security.SecurityUtil;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.GZIPInputStream;

@Service
@Transactional
public class HttpLogService
{

	@Autowired
	private HttpLogRepository httpLogRepository;

	public Long logIncoming(HttpServletRequest request) throws Exception
	{
		HttpLogEntity log = new HttpLogEntity();
		log.setUrl(request.getRequestURL().toString());
		log.setMethod(request.getMethod());
		log.setIp(request.getRemoteAddr());
		log.setParameters(getMasked(buildQueryJson(request.getQueryString())));
		//log.setRequestHeaders(getMasked(buildHeadersJson(request)));

		String requestData = getMasked(SecurityUtil.getCurrentRequestJSONObject());

		if(StringUtils.endsWith(request.getRequestURL(), "/sas/execute"))
		{
			try
			{
				requestData = new JSONObject(requestData).optString("query");
			}
			catch(Exception ex)
			{

			}
		}

		requestData = StringUtils.substring(requestData, 0, 1000);

		log.setRequestData(requestData);
		log.setThreadName(Thread.currentThread().getName());
		log.setCreatedTime(System.currentTimeMillis());
		log.setEntityType(0);
		log.setIsOutgoing(false);
		return httpLogRepository.save(log).getId();
	}

	public Long logOutgoing(HttpURLConnection connection, String requestJson)
	{
		HttpLogEntity log = new HttpLogEntity();
		log.setUrl(getURLString(connection));
		log.setMethod(connection.getRequestMethod());
		log.setIp(null);
		log.setParameters(getMasked(getQuery(connection)));
		log.setRequestHeaders(getMasked(buildHeadersJson(connection)));
		log.setRequestData(getMasked(requestJson));
		log.setThreadName(Thread.currentThread().getName());
		log.setCreatedTime(System.currentTimeMillis());
		log.setEntityType(0);
		log.setIsOutgoing(true);
		return httpLogRepository.save(log).getId();
	}

	public void updateWithResponse(Long httpLogId, HttpURLConnection connection)
	{
		Optional<HttpLogEntity> opt = httpLogRepository.findById(httpLogId);
		if(opt.isEmpty())
			return;
		HttpLogEntity log = opt.get();
		try
		{
			log.setStatusCode(connection.getResponseCode());
			String contentType = connection.getContentType();

			InputStream is = connection.getErrorStream();
			if(is == null)
			{
				is = connection.getInputStream();
			}

			if(contentType != null && contentType.contains("json"))
			{
				String encoding = connection.getHeaderField("Content-Encoding");
				if("gzip".equalsIgnoreCase(encoding))
				{
					is = new GZIPInputStream(is);
				}
			}

			byte[] bytes = is == null ? new byte[0] : is.readAllBytes();
			String responseData = bytes.length == 0 ? StringUtils.EMPTY : new String(bytes);
			log.setResponseData(getMasked(responseData));
			log.setResponseHeaders(getMasked(buildResponseHeadersJson(connection)));
		}
		catch(Exception e)
		{
			log.setExceptionDetails(getExceptionDetails(e));
		}
		finally
		{
			httpLogRepository.save(log);
		}
	}

	private String buildQueryJson(String query)
	{
		if(query == null || query.isEmpty())
			return null;
		Map<String, String> map = new HashMap<>();
		for(String part : query.split("&"))
		{
			String[] kv = part.split("=", 2);
			String k = kv.length > 0 ? kv[0] : "";
			String v = kv.length > 1 ? kv[1] : "";
			map.put(k, v);
		}
		return map.isEmpty() ? null : new JSONObject(map).toString();
	}

	private String buildHeadersJson(HttpServletRequest request)
	{
		Map<String, String> headers = new HashMap<>();
		Enumeration<String> names = request.getHeaderNames();
		while(names != null && names.hasMoreElements())
		{
			String name = names.nextElement();
			headers.put(name, request.getHeader(name));
		}
		return headers.isEmpty() ? null : new JSONObject(headers).toString();
	}

	private String buildHeadersJson(HttpURLConnection connection)
	{
		Map<String, String> headers = new HashMap<>();
		for(Map.Entry<String, java.util.List<String>> e : connection.getRequestProperties().entrySet())
		{
			if(e.getKey() == null)
				continue;
			headers.put(e.getKey(), String.join("", e.getValue()));
		}
		return headers.isEmpty() ? null : new JSONObject(headers).toString();
	}

	private String buildResponseHeadersJson(HttpURLConnection connection)
	{
		Map<String, String> headers = new HashMap<>();
		for(Map.Entry<String, java.util.List<String>> e : connection.getHeaderFields().entrySet())
		{
			if(e.getKey() == null)
				continue;
			headers.put(e.getKey(), String.join("", e.getValue()));
		}
		return headers.isEmpty() ? null : new JSONObject(headers).toString();
	}

	private String getURLString(HttpURLConnection connection)
	{
		return connection.getURL().getProtocol() + "://" + connection.getURL().getHost() + (connection.getURL().getPort() == -1 ? "" : (":" + connection.getURL().getPort())) + connection.getURL().getPath();
	}

	private String getQuery(HttpURLConnection connection)
	{
		return connection.getURL().getQuery();
	}

	private String getMasked(Object data)
	{
		if(Objects.isNull(data))
		{
			return null;
		}
		return data.toString().replaceAll(
			"(?i)([\"']?(access_token|refresh_token|token|authtoken|client_id|client_secret|secret|Authorization)[\"']?)\\s*([:=])\\s*([\"'])?([A-Za-z0-9\\-._~+/=]+)([\"'])?",
			"$1$3\"********\""
		);
	}

	private String getExceptionDetails(Exception e)
	{
		StringWriter sw = new StringWriter();
		e.printStackTrace(new PrintWriter(sw));
		return sw.toString();
	}

}
