package com.locallife.common.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;

/**
 * 雪花 ID 是 19 位 Long，超过 JS 的 {@code Number.MAX_SAFE_INTEGER}（9007199254740991）。
 * <p>
 * JSON 里按数字输出时，浏览器 {@code JSON.parse} 会四舍五入：例如
 * {@code 2129896581798473730} 变成 {@code 2129896581798473700}，再回传就查不到数据。
 * 典型表现是结算页选中的优惠券提交时报「优惠券不可用」，以及按 id 打开的发券任务详情 404。
 * <p>
 * 这里只把超出安全范围的 Long 写成字符串，计数、页码这类小整数仍然是数字，
 * 前端既不会丢精度，也不用改其它接口的取值方式。
 */
@Configuration
public class JacksonConfig {

    private static final long JS_MAX_SAFE_INTEGER = 9007199254740991L;

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jsSafeLongCustomizer() {
        return builder -> {
            SimpleModule module = new SimpleModule("js-safe-long");
            JsonSerializer<Long> serializer = new JsonSerializer<>() {
                @Override
                public void serialize(Long value, JsonGenerator gen, SerializerProvider provider)
                        throws IOException {
                    if (value == null) {
                        gen.writeNull();
                    } else if (value > JS_MAX_SAFE_INTEGER || value < -JS_MAX_SAFE_INTEGER) {
                        gen.writeString(value.toString());
                    } else {
                        gen.writeNumber(value);
                    }
                }
            };
            module.addSerializer(Long.class, serializer);
            module.addSerializer(Long.TYPE, serializer);
            builder.modulesToInstall(module);
        };
    }
}
