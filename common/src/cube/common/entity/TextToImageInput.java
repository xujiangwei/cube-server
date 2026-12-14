/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.common.entity;

import cube.aigc.ModelConfig;
import cube.common.JSONable;
import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigInteger;

/**
 * 文生图输入。
 *
 * <p>封装一次文生图请求的提示词、目标单元与生成参数；请求未指定的生成参数由单元配置提供。</p>
 */
public final class TextToImageInput implements JSONable {

    /**
     * 执行生成的目标单元名。
     */
    public final String unit;

    /**
     * 生成提示词文本。
     */
    public final String content;

    /**
     * 生成参数选项。
     */
    private final JSONObject option;

    /**
     * 构造函数。
     *
     * @param json 文生图输入的 JSON 格式。
     */
    public TextToImageInput(JSONObject json) {
        String name = json.has("unit") ? json.getString("unit").trim() : ModelConfig.GENERATING_IMAGE_UNIT;
        if (!ModelConfig.isTextToImageUnit(name)) {
            throw new IllegalArgumentException("Unsupported text to image unit");
        }
        this.unit = ModelConfig.GENERATING_IMAGE_UNIT;
        String content = json.getString("content");
        if (content.trim().isEmpty() || content.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("content must be nonempty text without NUL");
        }
        this.content = content.trim();
        this.option = new JSONObject();
        if (json.has("option")) {
            JSONObject supplied = json.getJSONObject("option");
            for (String key : supplied.keySet()) {
                long maximum;
                long minimum = 1;
                if ("seed".equals(key)) {
                    minimum = 0;
                    maximum = 4294967295L;
                } else if ("width".equals(key) || "height".equals(key) || "numInferenceSteps".equals(key)) {
                    maximum = Integer.MAX_VALUE;
                } else {
                    throw new IllegalArgumentException("Unsupported image option: " + key);
                }
                Object value = supplied.get(key);
                if (!(value instanceof Byte || value instanceof Short || value instanceof Integer
                        || value instanceof Long || value instanceof BigInteger)) {
                    throw new IllegalArgumentException(key + " must be an integer");
                }
                BigInteger number = new BigInteger(value.toString());
                if (number.compareTo(BigInteger.valueOf(minimum)) < 0
                        || number.compareTo(BigInteger.valueOf(maximum)) > 0) {
                    throw new IllegalArgumentException(key + " is out of range");
                }
                long integer = number.longValue();
                if (("width".equals(key) || "height".equals(key)) && integer % 16 != 0) {
                    throw new IllegalArgumentException(key + " must be a multiple of 16");
                }
                this.option.put(key, integer);
            }
        }
    }

    /**
     * 序列化为 JSON 格式。
     *
     * @return 返回 JSON 格式表示的数据。
     */
    @Override
    public JSONObject toJSON() {
        return new JSONObject()
                .put("unit", this.unit)
                .put("content", this.content)
                .put("option", new JSONObject(this.option.toString()));
    }

    /**
     * 序列化为单元可消费的 JSON 格式，附带空的生成历史与文件列表。
     *
     * @return 返回附带 history 与 files 字段的 JSON 数据。
     */
    public JSONObject toUnitJson() {
        return this.toJSON()
                .put("history", new JSONArray())
                .put("files", new JSONArray());
    }

    /**
     * 序列化为简易/紧凑的 JSON 格式。
     *
     * @return 返回 JSON 格式表示的数据。
     */
    @Override
    public JSONObject toCompactJSON() {
        return this.toJSON();
    }
}
