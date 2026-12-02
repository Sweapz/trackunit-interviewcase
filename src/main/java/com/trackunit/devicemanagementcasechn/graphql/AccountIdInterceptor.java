package com.trackunit.devicemanagementcasechn.graphql;

import graphql.ExecutionResult;
import graphql.GraphqlErrorBuilder;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.server.WebGraphQlInterceptor;
import org.springframework.graphql.server.WebGraphQlRequest;
import org.springframework.graphql.server.WebGraphQlResponse;
import org.springframework.graphql.support.DefaultExecutionGraphQlResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.Map;

@Component
public class AccountIdInterceptor implements WebGraphQlInterceptor {
    static final String ACCOUNT_ID_CONTEXT_KEY = "accountId";
    private static final String ACCOUNT_ID_HEADER = "X-Account-Id";

    @Override
    public Mono<WebGraphQlResponse> intercept(WebGraphQlRequest request, Chain chain) {
        String accountId = request.getHeaders().getFirst(ACCOUNT_ID_HEADER);
        if (accountId == null || accountId.isBlank()) {
            var error = GraphqlErrorBuilder.newError()
                    .message("X-Account-Id header is required")
                    .errorType(ErrorType.BAD_REQUEST)
                    .extensions(Map.of("code", "ACCOUNT_ID_REQUIRED"))
                    .build();
            var result = ExecutionResult.newExecutionResult().addError(error).build();
            return Mono.just(new WebGraphQlResponse(
                    new DefaultExecutionGraphQlResponse(request.toExecutionInput(), result)));
        }

        request.configureExecutionInput((input, builder) ->
                builder.graphQLContext(context -> context.put(ACCOUNT_ID_CONTEXT_KEY, accountId)).build());
        return chain.next(request);
    }
}
