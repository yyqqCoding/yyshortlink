package lol.jobb.shortlink.auth;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import lol.jobb.shortlink.mcp.KeyService;
import lol.jobb.shortlink.common.Problem;
import org.springframework.dao.DataAccessException;
public class IdentityFilter extends OncePerRequestFilter {
 private final Tokens tokens; private final KeyService keys;
 public IdentityFilter(Tokens tokens,KeyService keys){this.tokens=tokens;this.keys=keys;}
 @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException {
  try{
   Actor actor=null;String path=req.getServletPath();
   if(path.equals("/mcp")||path.startsWith("/mcp/")){actor=keys.authenticate(req);}
   else if(path.startsWith("/api/")&&!path.equals("/api/auth/csrf")&&!path.equals("/api/auth/login")){if(req.getCookies()!=null)for(Cookie c:req.getCookies())if(c.getName().equals("__Host-jobb_session"))actor=tokens.verify(c.getValue());}
   if(actor!=null)SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor,null,java.util.List.of()));
  }catch(Problem p){res.setStatus(p.status.value());res.setContentType("application/json;charset=UTF-8");res.getWriter().write("{\"success\":false,\"message\":\""+p.getMessage()+"\"}");return;}
   catch(org.springframework.data.redis.RedisConnectionFailureException e){res.sendError(503);return;}catch(DataAccessException e){res.sendError(503);return;}catch(Exception e){res.sendError(401);return;}
  chain.doFilter(req,res);
 }
}
