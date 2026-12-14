package lol.jobb.shortlink.mcp;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class McpConfiguration {

    @Bean
    ToolCallbackProvider tools(McpTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }
}
