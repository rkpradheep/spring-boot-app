package com.server.framework.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartResolver;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.server.framework.common.AppContextHolder;
import com.server.framework.common.AppProperties;
import com.server.framework.common.SecurityRequestWrapper;
import com.server.framework.entity.UserEntity;
import com.server.framework.error.AppException;
import com.server.framework.security.throttle.ThrottleNewHandler;
import com.server.framework.service.HttpLogService;
import com.server.framework.service.UserService;

@Component
public class SecurityFilter implements Filter
{
	private static final String IAM_TOKEN_COOKIE = "iam_token";
	private static final String LOGIN_PAGE = "/login";
	private static final String ROOT_PATH = "/";
	private static final String ZOHO_PATH = "/zoho";

	@Autowired
	private ApplicationContext applicationContext;

	static final ThreadLocal<UserEntity> CURRENT_USER_TL = new InheritableThreadLocal<>();
	static final ThreadLocal<String> CURRENT_ZOHO_USER_TL = new ThreadLocal<>();
	static final ThreadLocal<HttpServletRequest> CURRENT_REQUEST_TL = new ThreadLocal<>();
	static final ThreadLocal<ServletContext> SERVLET_CONTEXT_TL = new InheritableThreadLocal<>();
	static final ThreadLocal<Boolean> DISABLE_HTTP_LOG = new InheritableThreadLocal<>();

	@Autowired
	@Qualifier("handlerExceptionResolver")
	private HandlerExceptionResolver handlerExceptionResolver;

	@Autowired
	private ResourceLoader resourceLoader;
	private static final Logger LOGGER = Logger.getLogger(SecurityFilter.class.getName());

	@Autowired
	private HttpLogService httpLogService;

	@Autowired
	private UserService userService;

	public SecurityFilter(@Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping requestMappingHandlerMapping)
	{
		Map<RequestMappingInfo, ?> handlerMethods = requestMappingHandlerMapping.getHandlerMethods();

		for(RequestMappingInfo info : handlerMethods.keySet())
		{
			SecurityUtil.VALID_ENDPOINTS.addAll(info.getPatternValues());
		}
	}

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException
	{
		String oldThreadName = Thread.currentThread().getName();

		try
		{
			//Instrumentation code start
			HttpServletRequest httpServletRequest = (HttpServletRequest) request;
			boolean isMultipart = AppContextHolder.getBean(MultipartResolver.class).isMultipart(httpServletRequest);
			_doFilter(!isMultipart ? new SecurityRequestWrapper(httpServletRequest) : request, response, chain);
			//Instrumentation code end
		}
		finally
		{
			cleanupThreadLocals(oldThreadName);
		}
	}

	// Extracted method to allow easier instrumentation
	private void _doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException
	{
		HttpServletRequest httpRequest = (HttpServletRequest) request;
		HttpServletResponse httpResponse = (HttpServletResponse) response;

		setCookies(httpResponse);
		initializeThreadLocals(request);
		setResponseHeaders(httpResponse);

		if(SecurityUtil.isHealthCheckRequest())
		{
			chain.doFilter(request, response);
			return;
		}

		String zohoUserEmail = null;

		try
		{
			if((SecurityUtil.getCurrentRequestURI().equals("/zoho/oauth-tool") && StringUtils.isNotEmpty(SecurityUtil.getCurrentRequest().getParameter("state"))))
			{
				httpResponse.sendRedirect("/api/v1/zoho/auth?code=" + SecurityUtil.getCurrentRequest().getParameter("code") + "&origin=" + SecurityUtil.getCurrentRequest().getParameter("state"));
				return;
			}
			zohoUserEmail = handleZohoAuth();
		}
		catch(AppException ae)
		{
			if(ae.getErrorCode().equals("reauth_required"))
			{
				if(SecurityUtil.getCurrentRequestURI().startsWith("/api"))
				{
					handlerExceptionResolver.resolveException(httpRequest, httpResponse, null, ae);
					return;
				}
				httpResponse.sendRedirect((String) ((Map)ae.getData()).get("auth_uri"));
				return;
			}
			handlerExceptionResolver.resolveException(httpRequest, httpResponse, null, ae);
		}

		setThreadName(zohoUserEmail);

		logRequest();

		if(!validateEndpoint(httpResponse))
			return;

		if(!handleRateLimit(httpResponse))
			return;

		UserEntity userEntity = authenticateUser();
		CURRENT_USER_TL.set(userEntity);
		setUserDetailsInThread();

		if(handleEnvironmentRedirects(httpResponse))
			return;

		if(shouldSkipAuthentication())
		{
			handleSkipAuthentication(httpResponse, chain);
			return;
		}

		handleAuthentication(httpResponse, chain);
	}

	private static String handleZohoAuth()
	{
		try
		{
			if(!AppProperties.getProperty("environment", "development").equals("zoho") || (SecurityUtil.getCurrentRequestURI().startsWith("/api/v1/zoho/auth") || SecurityUtil.getCurrentRequestURI().startsWith("/zoho/login")))
			{
				return null;
			}
			return (String) Thread.currentThread().getContextClassLoader().loadClass("com.server.zoho.ZohoService").getDeclaredMethod("doAuthentication").invoke(null);
		}
		catch(InvocationTargetException e)
		{
			if(e.getTargetException() instanceof AppException)
			{
				throw (AppException) e.getTargetException();
			}
			LOGGER.log(Level.SEVERE, "Error during Zoho authentication", e);
		}
		catch(Exception e)
		{
			LOGGER.log(Level.SEVERE, "Error during Zoho authentication", e);
		}
		return null;
	}

	private void setCookies(HttpServletResponse httpResponse)
	{
		Cookie cookie = new Cookie("environment", AppProperties.getProperty("environment"));
		cookie.setHttpOnly(false);
		cookie.setPath("/");
		cookie.setMaxAge(-1);
		httpResponse.addCookie(cookie);
	}

	private void initializeThreadLocals(ServletRequest request)
	{
		ServletContext servletContext = request.getServletContext();
		HttpServletRequest httpRequest = (HttpServletRequest) request;

		SERVLET_CONTEXT_TL.set(servletContext);
		CURRENT_REQUEST_TL.set(httpRequest);
	}

	private void setResponseHeaders(HttpServletResponse httpResponse)
	{
		httpResponse.setHeader("Server_Build_Label", AppProperties.getProperty("build.label", "dev"));
	}

	private void logRequest()
	{
		if(!SecurityUtil.isResourceFetchRequest())
		{
			LOGGER.log(Level.INFO, "Request {0} from {1}", new Object[] {SecurityUtil.getCurrentRequest().getRequestURI(), SecurityUtil.getOriginatingUserIP()});
		}
	}

	private boolean validateEndpoint(HttpServletResponse httpResponse) throws IOException
	{
		String requestURI = SecurityUtil.getCurrentRequest().getRequestURI();
		boolean isH2ConsoleRequest = AppProperties.getBoolean("spring.h2.console.enabled") && requestURI.matches(AppProperties.getProperty("spring.h2.console.path") + "(/.*)?");
		boolean isValidEndpoint = SecurityUtil.isValidEndPoint(resourceLoader) || SecurityUtil.isValidWebSocketEndPoint(applicationContext, requestURI) || isH2ConsoleRequest;

		if(!isValidEndpoint)
		{
			if(requestURI.endsWith("/"))
			{
				httpResponse.sendRedirect(requestURI.replaceAll("/+$", ""));
			}
			else
			{
				httpResponse.sendError(HttpServletResponse.SC_NOT_FOUND);
			}
			return false;
		}
		return true;
	}

	private boolean handleRateLimit(HttpServletResponse httpResponse) throws IOException
	{
		if(!SecurityUtil.isResourceFetchRequest() && !ThrottleNewHandler.tryAcquire(httpResponse))
		{
			httpResponse.sendError(HttpStatus.TOO_MANY_REQUESTS.value());
			return false;
		}
		return true;
	}

	private boolean handleEnvironmentRedirects(HttpServletResponse httpResponse) throws IOException
	{
		String requestURI = SecurityUtil.getCurrentRequest().getRequestURI();
		if(AppProperties.getProperty("environment").equals("production") && requestURI.equals("/zoho/db-tool"))
		{
			httpResponse.sendRedirect(ROOT_PATH);
			return true;
		}
		else if(AppProperties.getProperty("environment", "development").equals("zoho") && !requestURI.startsWith(ZOHO_PATH) && !SecurityUtil.isLoginRequest() && !SecurityUtil.isAdminCall() && !SecurityUtil.isAdminUser() && !SecurityUtil.isResourceFetchRequest() && !requestURI.startsWith("/api"))
		{
			if(requestURI.equals("/") || requestURI.equals(StringUtils.EMPTY))
			{
				httpResponse.sendRedirect(ZOHO_PATH);
			}
			else
			{
				httpResponse.sendError(HttpStatus.FORBIDDEN.value());
			}
			return true;
		}
		return false;
	}

	private UserEntity authenticateUser()
	{
		String bearer = SecurityUtil.extractBearer();
		if(bearer != null)
		{
			return userService.findByToken(bearer).orElse(null);
		}
		else
		{
			String sessionId = SecurityUtil.getCookieValue(IAM_TOKEN_COOKIE);
			return sessionId != null ? userService.findBySession(sessionId).orElse(null) : null;
		}
	}

	private void setThreadName(String zohoUserEmail)
	{
		String userDetails = "";
		if(StringUtils.isNotEmpty(zohoUserEmail))
		{
			userDetails = "/" + zohoUserEmail;
		}
		else if(!SecurityUtil.isResourceFetchRequest() && SecurityUtil.isLoggedIn())
		{
			String currentUserName = SecurityUtil.getCurrentUser().getName();
			String currentUserId = SecurityUtil.getCurrentUser().getId().toString();
			userDetails = "/" + currentUserName + "-" + currentUserId;
		}

		String newThreadName = Thread.currentThread().getName() + SecurityUtil.getCurrentRequestURI() + userDetails;
		Thread.currentThread().setName(newThreadName);
	}

	private void setUserDetailsInThread()
	{
		if(!SecurityUtil.isResourceFetchRequest() && SecurityUtil.isLoggedIn())
		{
			String currentUserName = SecurityUtil.getCurrentUser().getName();
			String currentUserId = SecurityUtil.getCurrentUser().getId().toString();
			String userDetails = "/" + currentUserName + "-" + currentUserId;

			String newThreadName = Thread.currentThread().getName() + userDetails;
			Thread.currentThread().setName(newThreadName);
		}
	}

	private boolean shouldSkipAuthentication()
	{
		return AppProperties.getBooleanProperty("skip.authentication", false) ||
			SecurityUtil.canSkipAuthentication() || (!SecurityUtil.isAdminCall() && AppProperties.getProperty("environment").equals("zoho"));
	}

	private void handleSkipAuthentication(HttpServletResponse httpResponse, FilterChain chain) throws IOException, ServletException
	{
		if(SecurityUtil.getCurrentRequestURI().equals(LOGIN_PAGE) && SecurityUtil.isLoggedIn())
		{
			httpResponse.sendRedirect(ROOT_PATH);
			return;
		}

		logHttpRequest();
		chain.doFilter(SecurityUtil.getCurrentRequest(), httpResponse);
	}

	private void handleAuthentication(HttpServletResponse httpResponse, FilterChain chain) throws IOException, ServletException
	{
		if(SecurityUtil.isLoggedIn())
		{
			if(!SecurityUtil.isAdminUser() && SecurityUtil.isAdminCall())
			{
				httpResponse.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			logHttpRequest();
			chain.doFilter(SecurityUtil.getCurrentRequest(), httpResponse);
		}
		else
		{
			handleUnauthenticatedRequest(httpResponse);
		}
	}

	private void handleUnauthenticatedRequest(HttpServletResponse httpResponse) throws IOException
	{
		HttpServletRequest httpRequest = SecurityUtil.getCurrentRequest();
		String requestURL = httpRequest.getRequestURL().toString();
		if(SecurityUtil.isRestApi())
		{
			httpResponse.sendError(HttpStatus.UNAUTHORIZED.value());
		}
		else
		{
			String loginPage = httpRequest.getContextPath() + LOGIN_PAGE + "?redirect_uri=" + URLEncoder.encode(requestURL, StandardCharsets.UTF_8);
			httpResponse.sendRedirect(loginPage);
		}
	}

	private void logHttpRequest()
	{
		if(!SecurityUtil.isResourceFetchRequest() && !SecurityUtil.getCurrentRequest().getRequestURI().equals("/api/v1/admin/db/execute"))
		{
			try
			{
				httpLogService.logIncoming(SecurityUtil.getCurrentRequest());
			}
			catch(Exception ignore)
			{
			}
		}
	}

	private void cleanupThreadLocals(String oldThreadName)
	{
		CURRENT_USER_TL.remove();
		SERVLET_CONTEXT_TL.remove();
		CURRENT_REQUEST_TL.remove();
		DISABLE_HTTP_LOG.remove();
		Thread.currentThread().setName(oldThreadName);
	}
}


