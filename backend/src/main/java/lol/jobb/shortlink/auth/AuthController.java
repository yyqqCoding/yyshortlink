package lol.jobb.shortlink.auth;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.http.*;
import lol.jobb.shortlink.common.*;
@RestController @RequestMapping("/api/auth")
public class AuthController {
 private final Store store;private final Tokens tokens;private final Accounts accounts;
 public AuthController(Store store,Tokens tokens,Accounts accounts){this.store=store;this.tokens=tokens;this.accounts=accounts;}
 @GetMapping("/csrf") public Object csrf(CsrfToken token){return ApiResponse.ok(Map.of("token",token.getToken(),"headerName",token.getHeaderName()));}
 @PostMapping("/login") public ResponseEntity<?> login(@RequestBody Map<String,String> input,HttpServletRequest request){
  long id=accounts.authenticate(input.get("username"),input.get("password"),request.getRemoteAddr());
  return ResponseEntity.ok().header("Set-Cookie",cookie(tokens.issue(id),604800)).body(ApiResponse.ok(Map.of("authenticated",true)));
 }
 @GetMapping("/me") public Object me(){return ApiResponse.ok(store.one("select id,nickname,avatar_url,email from sys_user where id=?",Actor.current().userId()));}
 @PostMapping("/password") public ResponseEntity<?> password(@RequestBody Map<String,String> input){var actor=Actor.current();accounts.changePassword(actor.userId(),input.get("currentPassword"),input.get("newPassword"));return ResponseEntity.noContent().header("Set-Cookie",cookie("",0)).build();}
 @PostMapping("/logout") public ResponseEntity<?> logout(){tokens.revoke(Actor.current());return ResponseEntity.noContent().header("Set-Cookie",cookie("",0)).build();}
 private String cookie(String value,long seconds){return ResponseCookie.from("__Host-jobb_session",value).httpOnly(true).secure(true).sameSite("Lax").path("/").maxAge(seconds).build().toString();}
}
