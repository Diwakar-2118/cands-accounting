package com.fintech.qa.apitests;

import io.restassured.filter.Filter;
import io.restassured.filter.FilterContext;
import io.restassured.response.Response;
import io.restassured.specification.FilterableRequestSpecification;
import io.restassured.specification.FilterableResponseSpecification;

/** Records method, path, status and timing of every request for the run report. Never records headers or bodies. */
final class MetricsFilter implements Filter {

    private final String group;

    MetricsFilter(String group) {
        this.group = group;
    }

    @Override
    public Response filter(FilterableRequestSpecification req, FilterableResponseSpecification resSpec, FilterContext ctx) {
        long start = System.nanoTime();
        Response res = ctx.next(req, resSpec);
        long ms = (System.nanoTime() - start) / 1_000_000;
        String path = req.getURI().replaceFirst("^https?://[^/]+", "");
        byte[] body = res.getBody() == null ? new byte[0] : res.getBody().asByteArray();
        RunReport.request(group, req.getMethod(), path, res.statusCode(), ms, body.length);
        return res;
    }
}
