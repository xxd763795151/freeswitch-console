package io.github.xxd763795151.fsconsole.collector;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 每节点每分钟一条的聚合指标。
 */
@Data
@TableName("fs_metric_sample")
public class MetricSampleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long nodeId;
    /** 采样时间（分钟起点，epoch 毫秒）。 */
    private Long sampleTime;
    private Boolean online;
    /** 该分钟内 Channel 数平均值。 */
    private Integer channels;
    private Integer channelsMax;
    private Integer calls;
    private Integer sps;
    private Integer spsMax;
    private Integer maxSessions;
    private Integer gatewayUp;
    private Integer gatewayDown;
    private Integer apiLatencyMs;
    /** 该分钟内的 ESL 重连次数。 */
    private Integer reconnects;
}
