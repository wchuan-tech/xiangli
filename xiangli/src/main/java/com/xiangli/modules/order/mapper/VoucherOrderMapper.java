package com.xiangli.modules.order.mapper;

import com.xiangli.modules.order.entity.VoucherOrder;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * <p>
 *  Mapper 接口
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface VoucherOrderMapper extends BaseMapper<VoucherOrder> {

    @Select("SELECT status, COUNT(*) AS order_count FROM tb_voucher_order GROUP BY status")
    List<Map<String, Object>> aggregateStatusCounts();

}
