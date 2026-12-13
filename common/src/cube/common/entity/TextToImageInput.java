package cube.common.entity;

import cube.aigc.ModelConfig;
import cube.common.JSONable;
import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigInteger;

/** 文生图输入。未指定的生成参数由单元配置提供。 */
public final class TextToImageInput implements JSONable {

    public final String unit;
    public final String content;
    private final JSONObject option;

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

    @Override
    public JSONObject toJSON() {
        return new JSONObject().put("unit", this.unit).put("content", this.content)
                .put("option", new JSONObject(this.option.toString()));
    }

    public JSONObject toUnitJson() {
        return this.toJSON().put("history", new JSONArray()).put("files", new JSONArray());
    }

    @Override
    public JSONObject toCompactJSON() {
        return this.toJSON();
    }
}
