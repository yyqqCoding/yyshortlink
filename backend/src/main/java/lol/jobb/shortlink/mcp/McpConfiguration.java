package lol.jobb.shortlink.mcp;
import org.springframework.context.annotation.*;
import org.springframework.ai.tool.*;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
@Configuration public class McpConfiguration {
 @Bean ToolCallbackProvider tools(McpTools tools){return MethodToolCallbackProvider.builder().toolObjects(tools).build();}
}
