/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.service.aigc.unit;

import cell.core.talk.dialect.ActionDialect;
import cell.util.Utils;
import cell.util.log.Logger;
import cube.common.Packet;
import cube.common.action.AIGCAction;
import cube.common.entity.*;
import cube.common.state.AIGCStateCode;
import cube.service.aigc.AIGCService;
import cube.service.aigc.listener.TextToImageListener;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 单元独立队列中的文生图任务，所有执行出口均通知监听器。 */
public class TextToImageUnitMeta extends UnitMeta {

    public static final long TIMEOUT_MILLIS = 240000L;

    private final long sn = Utils.generateSerialNumber();
    private final AIGCChannel channel;
    private final TextToImageInput input;
    private final TextToImageListener listener;
    private final long queryTime = System.currentTimeMillis();
    private final AtomicBoolean completed = new AtomicBoolean();
    private final CountDownLatch completion = new CountDownLatch(1);

    // 执行与取消状态均由频道锁保护，与应答等待登记使用同一把锁。
    private Thread executionThread;
    private AIGCStateCode cancellation;

    public TextToImageUnitMeta(AIGCService service, AIGCUnit unit, AIGCChannel channel,
                               String text, TextToImageListener listener) {
        this(service, unit, channel, new TextToImageInput(new JSONObject()
                .put("unit", unit.getCapability().getName()).put("content", text)), listener);
    }

    public TextToImageUnitMeta(AIGCService service, AIGCUnit unit, AIGCChannel channel,
                               TextToImageInput input, TextToImageListener listener) {
        super(service, unit);
        this.channel = channel;
        this.input = input;
        this.listener = listener;
    }

    public long getSn() {
        return this.sn;
    }

    public AIGCChannel getChannel() {
        return this.channel;
    }

    public boolean canAwaitResponse() {
        synchronized (this.channel) {
            return !this.completed.get() && this.cancellation == null
                    && this.channel.getLastUnitMetaSn() == this.sn
                    && this.service.getTaskExecutor().isActiveTextToImage(this);
        }
    }

    public void cancel(AIGCStateCode state) {
        synchronized (this.channel) {
            if (this.completed.get()) {
                return;
            }
            this.cancellation = state;
            if (this.executionThread == null) {
                this.complete(state, null, null);
            } else {
                this.service.getCellet().interrupt(this.sn);
                this.executionThread.interrupt();
            }
        }
    }

    public void awaitCompletion(long timeoutNanos) {
        try {
            this.completion.await(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void onRejected() {
        this.complete(AIGCStateCode.UnitNoReady, null, null);
    }

    @Override
    public void process() {
        synchronized (this.channel) {
            if (!this.canAwaitResponse()) {
                this.complete(AIGCStateCode.Interrupted, null, null);
                return;
            }
            this.executionThread = Thread.currentThread();
        }
        AIGCStateCode state = AIGCStateCode.UnitError;
        JSONObject payload = null;
        GeneratingRecord record = null;
        try {
            if (this.listener != null) {
                try {
                    this.listener.onProcessing(this.channel);
                } catch (RuntimeException error) {
                    Logger.w(getClass(), "TextToImage processing callback failed", error);
                }
            }
            if (!this.canAwaitResponse()) {
                state = AIGCStateCode.Interrupted;
                return;
            }
            try {
                meterBegin();
            } catch (IllegalStateException unavailable) {
                state = AIGCStateCode.UsageUnavailable;
                return;
            }
            Packet request = new Packet(this.sn, AIGCAction.TextToImage.name, this.input.toUnitJson());
            ActionDialect dialect = this.service.getCellet().transmit(this.unit.getContext(),
                    request.toDialect(), TIMEOUT_MILLIS, this.sn, this);
            if (dialect == null) {
                state = Thread.currentThread().isInterrupted() ? AIGCStateCode.Interrupted : AIGCStateCode.Timeout;
                return;
            }
            if (this.service.getCellet().isInterruption(dialect)) {
                state = AIGCStateCode.Interrupted;
                return;
            }
            state = AIGCStateCode.DataStructureError;
            Packet response = new Packet(dialect);
            if (!request.sn.equals(response.sn) || !request.name.equals(response.name)) {
                state = AIGCStateCode.DataStructureError;
                return;
            }
            state = AIGCStateCode.parse(Packet.extractCode(response));
            // 单元以 Processing 返回繁忙终态，转换为 Future 可识别的 Busy。
            if (state == AIGCStateCode.Processing) {
                state = AIGCStateCode.Busy;
            } else if (state == AIGCStateCode.Inferencing) {
                // 此协议只返回一次最终应答，推理中状态属于非法应答。
                state = AIGCStateCode.DataStructureError;
            }
            payload = response.data.optJSONObject("data");
            if (state != AIGCStateCode.Ok) {
                return;
            }
            state = AIGCStateCode.DataStructureError;
            record = this.parseResult(payload);
            state = AIGCStateCode.Ok;
        } catch (RuntimeException error) {
            if (state == AIGCStateCode.Ok) {
                state = AIGCStateCode.DataStructureError;
            }
            Logger.w(getClass(), "TextToImage execution failed", error);
        } finally {
            this.complete(state, state == AIGCStateCode.Ok ? record : null, payload);
            synchronized (this.channel) {
                this.executionThread = null;
                if (this.cancellation != null) {
                    Thread.interrupted();
                }
            }
        }
    }

    private GeneratingRecord parseResult(JSONObject payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Missing image payload");
        }
        String unitName = this.unit.getCapability().getName();
        JSONObject result = new JSONObject(payload.getJSONObject("resultPayload").toString());
        JSONArray images = result.getJSONArray("images");
        if (images.length() == 0) {
            throw new IllegalArgumentException("Missing generated images");
        }
        result.getJSONObject("parameters");
        GeneratingRecord record = new GeneratingRecord(this.sn, unitName, this.input.content,
                payload.getString("response"), payload.optString("thought", ""), result,
                System.currentTimeMillis(), null);
        for (int i = 0; i < images.length(); i++) {
            JSONObject image = images.getJSONObject(i);
            imageInteger(image, "width", 1, Integer.MAX_VALUE);
            imageInteger(image, "height", 1, Integer.MAX_VALUE);
            imageInteger(image, "seed", 0, 4294967295L);
            FileLabel file = this.parseFile(image.getJSONObject("fileLabel"));
            image.put("fileLabel", file.toJSON());
            record.addAnswerFileLabel(file);
        }
        return record;
    }

    private static long imageInteger(JSONObject image, String key, long minimum, long maximum) {
        Object value = image.get(key);
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException("Invalid generated image " + key);
        }
        long integer = ((Number) value).longValue();
        if (integer < minimum || integer > maximum) {
            throw new IllegalArgumentException("Invalid generated image " + key);
        }
        return integer;
    }

    private FileLabel parseFile(JSONObject json) {
        FileLabel file = new FileLabel(json);
        if (file.getFileCode().trim().isEmpty()) {
            throw new IllegalArgumentException("Empty generated file code");
        }
        file.resetURLsToken(this.channel.getAuthToken().getCode());
        return file;
    }

    private void complete(AIGCStateCode state, GeneratingRecord record, JSONObject payload) {
        synchronized (this.channel) {
            if (!this.completed.compareAndSet(false, true)) {
                return;
            }
            if (this.cancellation != null) {
                state = this.cancellation;
                record = null;
            }
            if (!this.service.getTaskExecutor().finishTextToImage(this)) {
                state = AIGCStateCode.Interrupted;
                record = null;
            }
        }
        try {
            meterFinish(payload, state == AIGCStateCode.Ok ? "succeeded" : "failed");
        } catch (RuntimeException error) {
            Logger.w(getClass(), "TextToImage accounting failed", error);
        }
        if (record != null) {
            try {
                AIGCChatHistory history = new AIGCChatHistory(this.sn, this.channel.getCode(), record.unit,
                        this.channel.getDomain().getName());
                history.queryContactId = this.channel.getAuthToken().getContactId();
                history.queryTime = this.queryTime;
                history.queryContent = this.input.content;
                history.answerContactId = this.unit.getContact().getId();
                history.answerTime = record.timestamp;
                history.answerContent = record.answer == null ? record.outputAnswerFileLabelArray().toString() : record.answer;
                history.answerFileLabels = record.answerFileLabels;
                ExecutorService executor = this.service.getExecutor();
                if (executor != null) {
                    executor.execute(() -> this.service.getStorage().writeHistory(history));
                }
            } catch (RuntimeException error) {
                Logger.w(getClass(), "TextToImage history dispatch failed", error);
            }
        }
        if (this.listener != null) {
            try {
                if (state == AIGCStateCode.Ok) {
                    this.listener.onCompleted(record);
                } else {
                    this.listener.onFailed(this.channel, state);
                }
            } catch (RuntimeException error) {
                Logger.w(getClass(), "TextToImage completion callback failed", error);
            }
        }
        this.completion.countDown();
    }
}
