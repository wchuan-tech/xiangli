package com.xiangli.infrastructure.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xiangli.infrastructure.task.AsyncTask;
import org.apache.ibatis.annotations.Select;

import java.util.Map;
import java.util.List;

/**
 * 本地消息表 Mapper。
 */
public interface AsyncTaskMapper extends BaseMapper<AsyncTask> {

    @Select("SELECT type, status, COUNT(*) AS task_count FROM tb_async_task GROUP BY type, status")
    List<Map<String, Object>> aggregateStatusCounts();
}
