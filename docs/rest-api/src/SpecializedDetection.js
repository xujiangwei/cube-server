/**
 * @apiDefine SpecializedDetection 专项检测
 */

/**
 * @api {post} /specialized-detection/base/:token 专项图片检测
 * @apiName SpecializedDetectionImage
 * @apiGroup SpecializedDetection
 * @apiVersion 1.0.0
 * @apiDescription 按所选 profile 检测单张图片中的火烟、常见物体或热成像目标，返回类别、置信度和矩形位置。
 *                 <p>调用前先<a href="#api-Data_Management-申请对话频道">创建频道</a>，再通过<a href="#api-File_Processing-上传文件数据">上传文件数据</a>接口上传图片，并确认文件可查询。将频道码填入 <code>channel</code>，将文件码填入 <code>input.files</code>；频道和文件须属于当前用户和域。</p>
 *                 <h3>检测方案与可识别类别</h3>
 *                 <div class="table-scroll" tabindex="0" role="region" aria-label="检测方案与可识别类别">
 *                 <table><thead><tr><th>profile</th><th>适用画面</th><th>规范类别名与 classId</th><th>切片检测</th></tr></thead><tbody>
 *                 <tr><td><code>fire-smoke</code></td><td>地面火烟画面</td><td><code>fire</code>（0）、<code>smoke</code>（1）</td><td>整帧</td></tr>
 *                 <tr><td><code>uav-fire-smoke</code></td><td>航拍火烟画面</td><td><code>fire</code>（0）、<code>smoke</code>（1）</td><td>可选</td></tr>
 *                 <tr><td><code>thing</code></td><td>通用物体检测画面</td><td>见下方基础类别表</td><td>整帧</td></tr>
 *                 <tr><td><code>thermal-imagery</code></td><td>地面灰度或伪彩热图</td><td>见下方基础类别表</td><td>整帧</td></tr>
 *                 <tr><td><code>uav-thermal-imagery</code></td><td>航拍热像</td><td><code>person</code>（0）、<code>car</code>（1）、<code>bicycle</code>（2）、<code>other vehicle</code>（3）</td><td>可选</td></tr>
 *                 </tbody></table></div>
 *                 <p>热成像方案和航拍切片的可用范围以服务提供方为准。</p>
 *                 <p><code>classes</code> 是可选的类别过滤数组。类别名的大小写与空格须符合表格，重复项按首次出现顺序去重。省略 <code>classes</code> 时检测所选方案的全部可识别类别。<code>null</code>、空数组、非字符串项、空白名称及未知类别返回 400。类别过滤保留所选方案的原始编号。</p>
 *                 <p><code>confidence</code> 为置信度阈值 [0,1]：提高可减少低置信度结果，降低可保留更多候选目标；省略时使用服务默认值。</p>
 *                 <p>本接口在一次请求中返回结果。遍历 <code>resultPayload.refs[].boxes[]</code> 绘制检测框，按 <code>content</code> 区分类别、按 <code>classId</code> 对照下方表格；坐标以方向校正后的原图像素为准，缩放展示时按 <code>width</code>、<code>height</code> 同比换算。<code>refs=[]</code> 表示未检出目标，仍是成功结果，应以检测区域判断是否命中。</p>
 *                 <p>请求体最大 <code>64 KiB</code>，每次提交一张图片。检测可能需要较长时间，客户端请求超时建议大于 <code>190 秒</code>；出现 <code>429</code> 或 <code>503</code> 时延迟重试，其他错误按下方状态说明处理。</p>
 *                 <h3>基础类别表</h3>
 *                 <p><code>thing</code> 和 <code>thermal-imagery</code> 使用此表。<code>classId</code> 对应 <code>resultPayload.refs[].classId</code>，<code>classes</code> 和 <code>refs[].content</code> 使用「规范类别名」列的英文值。</p>
 *                 <div class="table-scroll" tabindex="0" role="region" aria-label="基础类别表">
 *                 <table><thead><tr><th>classId</th><th>规范类别名</th><th>中文名称</th></tr></thead><tbody>
 *                 <tr><td><code>0</code></td><td><code>person</code></td><td>人</td></tr>
 *                 <tr><td><code>1</code></td><td><code>bicycle</code></td><td>自行车</td></tr>
 *                 <tr><td><code>2</code></td><td><code>car</code></td><td>小汽车</td></tr>
 *                 <tr><td><code>3</code></td><td><code>motorcycle</code></td><td>摩托车</td></tr>
 *                 <tr><td><code>4</code></td><td><code>airplane</code></td><td>飞机</td></tr>
 *                 <tr><td><code>5</code></td><td><code>bus</code></td><td>公交车</td></tr>
 *                 <tr><td><code>6</code></td><td><code>train</code></td><td>火车</td></tr>
 *                 <tr><td><code>7</code></td><td><code>truck</code></td><td>卡车</td></tr>
 *                 <tr><td><code>8</code></td><td><code>boat</code></td><td>船</td></tr>
 *                 <tr><td><code>9</code></td><td><code>traffic light</code></td><td>交通信号灯</td></tr>
 *                 <tr><td><code>10</code></td><td><code>fire hydrant</code></td><td>消防栓</td></tr>
 *                 <tr><td><code>11</code></td><td><code>stop sign</code></td><td>停车标志</td></tr>
 *                 <tr><td><code>12</code></td><td><code>parking meter</code></td><td>停车计时器</td></tr>
 *                 <tr><td><code>13</code></td><td><code>bench</code></td><td>长椅</td></tr>
 *                 <tr><td><code>14</code></td><td><code>bird</code></td><td>鸟</td></tr>
 *                 <tr><td><code>15</code></td><td><code>cat</code></td><td>猫</td></tr>
 *                 <tr><td><code>16</code></td><td><code>dog</code></td><td>狗</td></tr>
 *                 <tr><td><code>17</code></td><td><code>horse</code></td><td>马</td></tr>
 *                 <tr><td><code>18</code></td><td><code>sheep</code></td><td>绵羊</td></tr>
 *                 <tr><td><code>19</code></td><td><code>cow</code></td><td>牛</td></tr>
 *                 <tr><td><code>20</code></td><td><code>elephant</code></td><td>大象</td></tr>
 *                 <tr><td><code>21</code></td><td><code>bear</code></td><td>熊</td></tr>
 *                 <tr><td><code>22</code></td><td><code>zebra</code></td><td>斑马</td></tr>
 *                 <tr><td><code>23</code></td><td><code>giraffe</code></td><td>长颈鹿</td></tr>
 *                 <tr><td><code>24</code></td><td><code>backpack</code></td><td>背包</td></tr>
 *                 <tr><td><code>25</code></td><td><code>umbrella</code></td><td>雨伞</td></tr>
 *                 <tr><td><code>26</code></td><td><code>handbag</code></td><td>手提包</td></tr>
 *                 <tr><td><code>27</code></td><td><code>tie</code></td><td>领带</td></tr>
 *                 <tr><td><code>28</code></td><td><code>suitcase</code></td><td>行李箱</td></tr>
 *                 <tr><td><code>29</code></td><td><code>frisbee</code></td><td>飞盘</td></tr>
 *                 <tr><td><code>30</code></td><td><code>skis</code></td><td>滑雪双板</td></tr>
 *                 <tr><td><code>31</code></td><td><code>snowboard</code></td><td>单板滑雪板</td></tr>
 *                 <tr><td><code>32</code></td><td><code>sports ball</code></td><td>运动球</td></tr>
 *                 <tr><td><code>33</code></td><td><code>kite</code></td><td>风筝</td></tr>
 *                 <tr><td><code>34</code></td><td><code>baseball bat</code></td><td>棒球棒</td></tr>
 *                 <tr><td><code>35</code></td><td><code>baseball glove</code></td><td>棒球手套</td></tr>
 *                 <tr><td><code>36</code></td><td><code>skateboard</code></td><td>滑板</td></tr>
 *                 <tr><td><code>37</code></td><td><code>surfboard</code></td><td>冲浪板</td></tr>
 *                 <tr><td><code>38</code></td><td><code>tennis racket</code></td><td>网球拍</td></tr>
 *                 <tr><td><code>39</code></td><td><code>bottle</code></td><td>瓶子</td></tr>
 *                 <tr><td><code>40</code></td><td><code>wine glass</code></td><td>高脚杯</td></tr>
 *                 <tr><td><code>41</code></td><td><code>cup</code></td><td>杯子</td></tr>
 *                 <tr><td><code>42</code></td><td><code>fork</code></td><td>叉子</td></tr>
 *                 <tr><td><code>43</code></td><td><code>knife</code></td><td>餐刀</td></tr>
 *                 <tr><td><code>44</code></td><td><code>spoon</code></td><td>勺子</td></tr>
 *                 <tr><td><code>45</code></td><td><code>bowl</code></td><td>碗</td></tr>
 *                 <tr><td><code>46</code></td><td><code>banana</code></td><td>香蕉</td></tr>
 *                 <tr><td><code>47</code></td><td><code>apple</code></td><td>苹果</td></tr>
 *                 <tr><td><code>48</code></td><td><code>sandwich</code></td><td>三明治</td></tr>
 *                 <tr><td><code>49</code></td><td><code>orange</code></td><td>橙子</td></tr>
 *                 <tr><td><code>50</code></td><td><code>broccoli</code></td><td>西兰花</td></tr>
 *                 <tr><td><code>51</code></td><td><code>carrot</code></td><td>胡萝卜</td></tr>
 *                 <tr><td><code>52</code></td><td><code>hot dog</code></td><td>热狗</td></tr>
 *                 <tr><td><code>53</code></td><td><code>pizza</code></td><td>披萨</td></tr>
 *                 <tr><td><code>54</code></td><td><code>donut</code></td><td>甜甜圈</td></tr>
 *                 <tr><td><code>55</code></td><td><code>cake</code></td><td>蛋糕</td></tr>
 *                 <tr><td><code>56</code></td><td><code>chair</code></td><td>椅子</td></tr>
 *                 <tr><td><code>57</code></td><td><code>couch</code></td><td>沙发</td></tr>
 *                 <tr><td><code>58</code></td><td><code>potted plant</code></td><td>盆栽</td></tr>
 *                 <tr><td><code>59</code></td><td><code>bed</code></td><td>床</td></tr>
 *                 <tr><td><code>60</code></td><td><code>dining table</code></td><td>餐桌</td></tr>
 *                 <tr><td><code>61</code></td><td><code>toilet</code></td><td>马桶</td></tr>
 *                 <tr><td><code>62</code></td><td><code>tv</code></td><td>电视机</td></tr>
 *                 <tr><td><code>63</code></td><td><code>laptop</code></td><td>笔记本电脑</td></tr>
 *                 <tr><td><code>64</code></td><td><code>mouse</code></td><td>鼠标</td></tr>
 *                 <tr><td><code>65</code></td><td><code>remote</code></td><td>遥控器</td></tr>
 *                 <tr><td><code>66</code></td><td><code>keyboard</code></td><td>键盘</td></tr>
 *                 <tr><td><code>67</code></td><td><code>cell phone</code></td><td>手机</td></tr>
 *                 <tr><td><code>68</code></td><td><code>microwave</code></td><td>微波炉</td></tr>
 *                 <tr><td><code>69</code></td><td><code>oven</code></td><td>烤箱</td></tr>
 *                 <tr><td><code>70</code></td><td><code>toaster</code></td><td>烤面包机</td></tr>
 *                 <tr><td><code>71</code></td><td><code>sink</code></td><td>水槽</td></tr>
 *                 <tr><td><code>72</code></td><td><code>refrigerator</code></td><td>冰箱</td></tr>
 *                 <tr><td><code>73</code></td><td><code>book</code></td><td>书</td></tr>
 *                 <tr><td><code>74</code></td><td><code>clock</code></td><td>时钟</td></tr>
 *                 <tr><td><code>75</code></td><td><code>vase</code></td><td>花瓶</td></tr>
 *                 <tr><td><code>76</code></td><td><code>scissors</code></td><td>剪刀</td></tr>
 *                 <tr><td><code>77</code></td><td><code>teddy bear</code></td><td>泰迪熊</td></tr>
 *                 <tr><td><code>78</code></td><td><code>hair drier</code></td><td>吹风机</td></tr>
 *                 <tr><td><code>79</code></td><td><code>toothbrush</code></td><td>牙刷</td></tr>
 *                 </tbody></table></div>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/specialized-detection/base/{token}
 *
 * @apiExample {json} 图片检测请求:
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"],
 *         "option": {"profile": "fire-smoke", "confidence": 0.4}
 *       }
 *     }
 *
 * @apiParamExample {json} 通用物体：不传 classes，检测全部类别
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"],
 *         "option": {"profile": "thing", "confidence": 0.5}
 *       }
 *     }
 *
 * @apiParamExample {json} 通用物体：只检测人和车
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"],
 *         "option": {"profile": "thing", "classes": ["person", "car"], "confidence": 0.5}
 *       }
 *     }
 *
 * @apiParamExample {json} 地面热像检测行人和车辆
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"],
 *         "option": {"profile": "thermal-imagery", "classes": ["person", "car", "motorcycle"]}
 *       }
 *     }
 *
 * @apiParamExample {json} 航拍热像切片检测车辆
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"],
 *         "option": {"profile": "uav-thermal-imagery", "classes": ["car", "other vehicle"], "sliced": true}
 *       }
 *     }
 *
 * @apiParamExample {json} 无人机图片：启用小目标增强并调整阈值
 *     {
 *         "channel": "inspection-001",
 *         "input": {
 *             "files": [
 *                 "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"
 *             ],
 *             "option": {
 *                 "profile": "uav-fire-smoke",
 *                 "confidence": 0.35,
 *                 "sliced": true
 *             }
 *         }
 *     }
 *
 * @apiParam {String} token 授权令牌。
 * @apiHeader {String} Content-Type application/json
 * @apiHeader {String} [x-baize-api-device] 获取令牌时使用的客户端设备名。
 * @apiHeader {String} [x-baize-api-platform] 获取令牌时使用的客户端平台。
 * @apiBody {String} channel 当前用户已创建的频道码。
 * @apiBody {Object} input 待检测图片及检测参数。
 * @apiBody {String} [input.unit=SpecializedDetection] 固定能力名。
 * @apiBody {String[]} input.files 一个上传完成的 64 位文件码；不接受本地路径、HTTP 媒体地址或文件元数据对象。
 * @apiBody {Object} input.option 检测参数。
 * @apiBody {String} [input.option.operation=detect] 图片操作。
 * @apiBody {String} input.option.profile 从「检测方案与可识别类别」表选择所需方案。使用 <code>fire-smoke</code> 检测地面画面中的火焰和烟雾。
 * @apiBody {String[]} [input.option.classes] 可选类别过滤数组，元素为所选方案的规范英文类别名。<strong>不传该字段即检测该方案的全部可识别类别</strong>。传入时只返回指定类别，按首次出现顺序去重。null、空数组、非字符串项、空白名称及未知类别均返回 400。
 * @apiBody {Number} [input.option.confidence] 阈值 [0,1]，省略时使用服务默认值。
 * @apiBody {Boolean} [input.option.sliced=false] 可为 <code>uav-fire-smoke</code> 或 <code>uav-thermal-imagery</code> 启用切片检测，具体以服务提供方支持的范围为准。
 * @apiSuccess {Number} sn 本次检测的请求编号，可用于关联请求与结果。
 * @apiSuccess {String} unit SpecializedDetection。
 * @apiSuccess {Number} timestamp 检测结果的 Unix 毫秒时间戳。
 * @apiSuccess {String} response 检测结果的文字说明，可能为空；目标信息以 resultPayload 为准。
 * @apiSuccess {String} thought 补充说明，可能为空。
 * @apiSuccess {Object} resultPayload 检测结果，坐标基于方向校正后的原图像素。
 * @apiSuccess {String} resultPayload.profile 本次请求的检测方案。按该方案的类别表解读检测结果。
 * @apiSuccess {Number} resultPayload.width 图片宽度，单位：像素。
 * @apiSuccess {Number} resultPayload.height 图片高度，单位：像素。
 * @apiSuccess {Object[]} resultPayload.refs 检测区域，未命中时为 []；命中时包含 content、classId、boxes 和 points。
 * @apiSuccess {String} resultPayload.refs.content 所选方案表中的规范英文类别名。
 * @apiSuccess {Number} resultPayload.refs.classId 类别编号由所选方案确定。例如 <code>car</code> 在 <code>uav-thermal-imagery</code> 中为 1，在 <code>thing</code> 和 <code>thermal-imagery</code> 中为 2。类别过滤保留原编号。
 * @apiSuccess {Array} resultPayload.refs.points 预留的检测点列表，返回 []。
 * @apiSuccess {Object[]} resultPayload.refs.boxes 检测框，字段为 x1、y1、x2、y2、confidence；左上角为 (x1,y1)，右下角为 (x2,y2)。
 * @apiSuccess {Number} resultPayload.refs.boxes.x1 左上角横坐标，单位：原图像素。
 * @apiSuccess {Number} resultPayload.refs.boxes.y1 左上角纵坐标，单位：原图像素。
 * @apiSuccess {Number} resultPayload.refs.boxes.x2 右下角横坐标，单位：原图像素。
 * @apiSuccess {Number} resultPayload.refs.boxes.y2 右下角纵坐标，单位：原图像素。
 * @apiSuccess {Number} resultPayload.refs.boxes.confidence 检测置信度，范围 [0,1]。
 * @apiSuccess {Object} performance 本次检测的用量与处理耗时。
 * @apiSuccess {Number} performance.inputTokens 实际输入词元数；0 是合法值。
 * @apiSuccess {Number} performance.outputTokens 实际输出词元数；0 是合法值。
 * @apiSuccess {String} performance.elapsed 耗时的十进制字符串，单位：毫秒。
 *
 * @apiSuccessExample {json} 同时检出火焰和烟雾（HTTP 200）
 *     {
 *         "sn": 123456789,
 *         "unit": "SpecializedDetection",
 *         "timestamp": 1793322000000,
 *         "response": "",
 *         "thought": "",
 *         "resultPayload": {
 *             "profile": "fire-smoke",
 *             "width": 1920,
 *             "height": 1080,
 *             "refs": [
 *                 {
 *                     "content": "fire",
 *                     "classId": 0,
 *                     "boxes": [
 *                         {
 *                             "x1": 120,
 *                             "y1": 380,
 *                             "x2": 310,
 *                             "y2": 620,
 *                             "confidence": 0.93
 *                         }
 *                     ],
 *                     "points": []
 *                 },
 *                 {
 *                     "content": "smoke",
 *                     "classId": 1,
 *                     "boxes": [
 *                         {
 *                             "x1": 100,
 *                             "y1": 140,
 *                             "x2": 480,
 *                             "y2": 400,
 *                             "confidence": 0.87
 *                         }
 *                     ],
 *                     "points": []
 *                 }
 *             ]
 *         },
 *         "performance": {
 *             "inputTokens": 0,
 *             "outputTokens": 0,
 *             "elapsed": "86"
 *         }
 *     }
 *
 * @apiSuccessExample {json} 未检出目标（仍为成功）:（HTTP 200）
 *     {
 *       "sn": 123456789,
 *       "unit": "SpecializedDetection",
 *       "timestamp": 1793322000000,
 *       "response": "",
 *       "thought": "",
 *       "resultPayload": {"profile": "fire-smoke", "width": 1920, "height": 1080, "refs": []},
 *       "performance": {"inputTokens": 0, "outputTokens": 0, "elapsed": "30"}
 *     }
 *
 * @apiSuccessExample {json} 通用物体检测：类别过滤后仍使用原类别编号（HTTP 200）
 *     {
 *       "sn": 123456790,
 *       "unit": "SpecializedDetection",
 *       "timestamp": 1793322000000,
 *       "response": "",
 *       "thought": "",
 *       "resultPayload": {
 *         "profile": "thing",
 *         "width": 1920,
 *         "height": 1080,
 *         "refs": [
 *           {"content":"person","classId":0,"boxes":[{"x1":100,"y1":120,"x2":240,"y2":600,"confidence":0.93}],"points":[]},
 *           {"content":"car","classId":2,"boxes":[{"x1":500,"y1":350,"x2":950,"y2":700,"confidence":0.89}],"points":[]}
 *         ]
 *       },
 *       "performance": {"inputTokens":0,"outputTokens":0,"elapsed":"120"}
 *     }
 *
 * @apiError {Object} error 错误详情。包含 state、code、reason 和 message。
 * @apiError {Number} error.state HTTP 状态码，与本次 HTTP 响应状态一致。
 * @apiError {Number} error.code 业务状态码，例如 1 参数错误、7 忙碌、31 检测失败或超时。
 * @apiError {String} error.reason 稳定的错误原因标识，如 UNIT_REJECTED、REQUEST_TOO_LARGE、DETECTION_TIMEOUT。
 * @apiError {String} error.message 供排查问题的错误说明文本。
 * @apiErrorExample {json} 检测方案不可用：检查 profile 或联系服务提供方（HTTP 400）
 *     {"error":{"state":400,"code":1,"reason":"UNIT_REJECTED","message":"Specialized detection failed (code 1)"}}
 *
 * @apiErrorExample {json} 忙碌:（HTTP 429）
 *     {"error":{"state":429,"code":7,"reason":"UNIT_REJECTED","message":"Specialized detection failed (code 7)"}}
 *
 * @apiError 400 参数或请求能力不支持。检查 profile、classes、sliced、字段类型及取值范围；input 仅接受 unit、files、option。
 * @apiError 401 认证失败。检查令牌有效期及设备、平台请求头。
 * @apiError 403 无权访问频道或文件。使用当前用户和域所属的资源。
 * @apiError 404 资源不存在。确认文件码正确且图片已上传完成。
 * @apiError 413 请求体过大。JSON 请求体须在 64 KiB 内，媒体通过文件接口上传。
 * @apiError 422 媒体无法处理。检查上传文件是否完整、格式是否可用。
 * @apiError 429 服务繁忙。降低并发并延迟重试。
 * @apiError 502 检测失败。可稍后重试，持续失败时提供错误码并联系服务提供方。
 * @apiError 503 服务暂不可用。稍后重试或联系服务提供方。
 * @apiError 504 请求超时。提示本次检测未能及时完成，避免连续重复提交同一图片。

 */

/**
 * @api {post} /specialized-detection/stream/:token 专项视频后台会话
 * @apiName SpecializedDetectionStream
 * @apiGroup SpecializedDetection
 * @apiVersion 1.0.0
 * @apiDescription 按所选 profile 持续检测视频文件或 RTSP(S) 实时画面中的火烟、常见物体或热成像目标。命中目标时向指定地址推送带检测框的 PNG 图片。
 *                 <p>先创建频道。检测视频文件时先上传并取得文件码；检测实时视频时提供服务端可访问的 RTSP(S) 地址。使用 <code>operation=start</code> 创建会话，保存返回的 <code>resultPayload.streamId</code>，之后通过同一接口的 <code>status</code> 查询进度、<code>stop</code> 停止会话。</p>
 *                 <p>地面火烟视频选择 <code>fire-smoke</code>，航拍火烟视频选择 <code>uav-fire-smoke</code>。地面热像视频选择 <code>thermal-imagery</code>，航拍热像视频选择 <code>uav-thermal-imagery</code>。类别名、编号和切片支持见<a href="#api-SpecializedDetection-SpecializedDetectionImage">专项图片检测</a>的「检测方案与可识别类别」表。</p>
 *                 <p>启动成功表示会话已创建，媒体仍可能处于 <code>starting</code> 状态。<code>running</code> 表示正在接收画面，<code>reconnecting</code> 表示正在重新连接视频源，<code>stopping</code> 表示正在停止，<code>stopped</code> 和 <code>failed</code> 表示会话已结束。视频文件可读取 <code>progress</code> 展示播放进度，实时视频的进度为 <code>null</code>。成功查询会话时返回 HTTP 200，状态和结束原因分别读取 <code>resultPayload.status</code> 和 <code>stopReason</code>。</p>
 *                 <p>RTSP 会话长时间未收到画面时会结束，可从 <code>idleTimeoutSeconds</code> 读取无画面时限。首帧到达后，时限从最近一次收帧起算，重连期间继续计时。因无画面超时而结束时，<code>stopReason</code> 为 <code>idleTimeout</code>。</p>
 *                 <p>接收回调的地址须可被检测服务访问，并支持 <code>POST</code> 二进制请求。请求类型为 <code>image/png</code>，<code>X-VLM-Event-Id</code> 为事件标识，同一事件可能重复投递，请据此去重。检测元数据位于 PNG 的 <code>vlm_meta</code> 文本信息中，包含会话标识、时间、画面位置和检测框；其中 <code>resultPayload</code> 与图片检测结果结构一致，按 <code>profile</code>、<code>refs[].content</code> 和 <code>refs[].classId</code> 读取类别。下方示例展示读取方法。</p>
 *                 <p><code>inferenceFps</code> 设置候选帧采样率上限。录像按播放时间推进。处理、回调、间隔等待或服务繁忙期间可能跳过候选帧，可用 <code>droppedFrames</code> 查看累计跳过的帧数。</p>
 *                 <p>命中时，<code>intervalSeconds</code> 从本次分析和 PNG 回调投递结束后开始计时，投递包含可能的重试。未命中或单帧推理失败时，从本次分析结束后计时。单帧推理失败或回调投递失败后，会话继续处理后续候选帧。可通过 <code>inferenceFailures</code> 和 <code>callbackFailures</code> 查询累计失败次数。录像播放到末尾时会等待当前已取帧处理完毕。</p>
 *                 <p>类别过滤后有目标达到阈值时才算命中。从会话快照的 <code>profile</code> 和 <code>parameters</code> 查看生效参数。更改参数需停止后重新启动。</p>
 *                 <p>查询和停止时使用创建会话的用户身份，将 <code>files</code> 设为空数组，并在 <code>option</code> 中仅传 <code>operation</code> 和 <code>streamId</code>。停止期间允许继续查询或停止。启动请求超时后，检测仍可能继续。请先核查已收到的回调或联系服务提供方，避免立即重复创建。服务重启后需重新建立会话。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/specialized-detection/stream/{token}
 *
 * @apiExample {json} 启动 RTSP 检测:
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["rtsp://camera.example.com/live"],
 *         "option": {
 *           "operation": "start",
 *           "profile": "uav-fire-smoke",
 *           "sliced": true,
 *           "callbackUrl": "https://receiver.example.com/detection",
 *           "intervalSeconds": 10,
 *           "inferenceFps": 1
 *         }
 *       }
 *     }
 *
 * @apiParamExample {json} 启动航拍热像 RTSP 切片检测
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["rtsp://camera.example.com/thermal"],
 *         "option": {
 *           "operation": "start",
 *           "profile": "uav-thermal-imagery",
 *           "classes": ["person", "car", "other vehicle"],
 *           "sliced": true,
 *           "callbackUrl": "https://receiver.example.com/detection"
 *         }
 *       }
 *     }
 *
 * @apiParamExample {json} 查询会话（替换 streamId）:
 *     {
 *       "channel": "inspection-001",
 *       "input": {"files": [], "option": {"operation": "status", "streamId": "<启动返回的streamId>"}}
 *     }
 *
 * @apiParamExample {json} 停止会话（替换 streamId）:
 *     {
 *       "channel": "inspection-001",
 *       "input": {"files": [], "option": {"operation": "stop", "streamId": "<启动返回的streamId>"}}
 *     }
 *
 * @apiParamExample {json} 检测已上传的地面视频中的火焰和烟雾
 *     {
 *         "channel": "inspection-001",
 *         "input": {
 *             "files": [
 *                 "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"
 *             ],
 *             "option": {
 *                 "operation": "start",
 *                 "profile": "fire-smoke",
 *                 "confidence": 0.4,
 *                 "callbackUrl": "https://receiver.example.com/detection",
 *                 "intervalSeconds": 5,
 *                 "inferenceFps": 2
 *             }
 *         }
 *     }
 *
 * @apiParamExample {json} 通用物体视频：仅在人或车达到阈值时回调
 *     {
 *       "channel": "inspection-001",
 *       "input": {
 *         "files": ["UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"],
 *         "option": {
 *           "operation": "start",
 *           "profile": "thing",
 *           "classes": ["person", "car"],
 *           "confidence": 0.5,
 *           "callbackUrl": "https://receiver.example.com/detection",
 *           "intervalSeconds": 5,
 *           "inferenceFps": 1
 *         }
 *       }
 *     }
 *
 * @apiParam {String} token 授权令牌。
 * @apiHeader {String} Content-Type application/json
 * @apiHeader {String} [x-baize-api-device] 获取令牌时使用的客户端设备名。
 * @apiHeader {String} [x-baize-api-platform] 获取令牌时使用的客户端平台。
 * @apiBody {String} channel 调用者所属频道。
 * @apiBody {Object} input 专项输入。
 * @apiBody {String} [input.unit=SpecializedDetection] 固定能力名。
 * @apiBody {String[]} input.files start 为一个上传完成的 64 位视频文件码或 RTSP(S) 地址，status/stop 为 []；不接受本地路径、HTTP 媒体地址或文件元数据对象。
 * @apiBody {Object} input.option start 参数或控制参数。
 * @apiBody {String="start","status","stop"} input.option.operation 操作。
 * @apiBody {String} [input.option.profile] start 必填。从专项图片检测的「检测方案与可识别类别」表选择所需方案。
 * @apiBody {String[]} [input.option.classes] start 可选，规范英文类别名数组，按首次出现顺序去重；<strong>不传该字段即检测该方案的全部可识别类别</strong>。null、空数组、错误类型、空白名称及未知类别返回 400。先过滤再判断视频命中，绑定到会话，不用于 status/stop。
 * @apiBody {String} [input.option.callbackUrl] start 必填，检测服务可访问的 HTTP(S) PNG 接收地址。
 * @apiBody {Number} [input.option.confidence] start 可选，置信度阈值 [0,1]；提高阈值可减少低置信度检测框。
 * @apiBody {Boolean} [input.option.sliced=false] start 可选。可为 <code>uav-fire-smoke</code> 或 <code>uav-thermal-imagery</code> 启用切片检测，具体以服务提供方支持的范围为准。
 * @apiBody {Number} [input.option.intervalSeconds] start 每次分析和相关回调结束到下次可取帧之间的等待时间 [0,86400] 秒。设为 0 时处理结束后即可取下一张新帧。省略时使用服务默认值，未配置时为 5 秒。
 * @apiBody {Number} [input.option.inferenceFps] start 候选帧采样率上限 [0.1,60] 帧/秒。省略时使用服务默认值，未配置时每秒 5 帧。
 * @apiBody {String} [input.option.streamId] status/stop 必填；控制只允许 operation 和 streamId。
 * @apiSuccess {Object} resultPayload 会话快照，含 streamId、status、profile、统计数据等。
 * @apiSuccess {String} resultPayload.profile 本次会话使用的检测 profile。
 * @apiSuccess {String} resultPayload.sourceType 输入类型：video 为视频文件，rtsp 为 RTSP(S)。
 * @apiSuccess {Number} resultPayload.startedAt 会话创建时间，Unix 毫秒时间戳。
 * @apiSuccess {Number/Null} resultPayload.stoppedAt 会话结束时间，Unix 毫秒时间戳；尚未结束时为 null。
 * @apiSuccess {String/Null} resultPayload.stopReason 停止原因；尚无原因时为 null。
 * @apiSuccess {String/Null} resultPayload.lastError 最近记录的错误说明。会话恢复处理后可清除为 null，累计失败次数见对应计数器。
 * @apiSuccess {Number/Null} resultPayload.lastDataAt 最近收到完整视频帧的 Unix 毫秒时间戳，首帧到达前为 null。
 * @apiSuccess {Number/Null} resultPayload.durationSeconds 视频总时长，单位：秒；未知或 RTSP 时为 null。
 * @apiSuccess {Number} resultPayload.positionSeconds 当前解码位置，单位为秒。跳过的候选帧也会推进该位置。
 * @apiSuccess {Number/Null} resultPayload.progress 录像播放进度 [0,1]。总时长未知时为 null。
 * @apiSuccess {Number} resultPayload.inferenceFps 本会话采用的候选帧采样率上限，单位为帧/秒。
 * @apiSuccess {Number/Null} resultPayload.idleTimeoutSeconds RTSP 无画面时限，单位为秒。视频文件为 null。
 * @apiSuccess {Number} resultPayload.intervalSeconds 每次分析和相关回调结束到下次可取帧之间的等待时间，单位为秒。
 * @apiSuccess {Object} resultPayload.parameters 会话启动时固定的检测参数。
 * @apiSuccess {Number} resultPayload.parameters.confidence 生效的置信度阈值。
 * @apiSuccess {Boolean} resultPayload.parameters.sliced 是否使用切片检测。
 * @apiSuccess {String[]/Null} resultPayload.parameters.classes 去重后的规范类别名；未指定过滤条件时为 null，类别编号保持不变。
 * @apiSuccess {Object} resultPayload.input 输入媒体状态。
 * @apiSuccess {String} resultPayload.input.url 输入源的描述地址，仅供展示和诊断；后续查询、停止仍使用 streamId，文件访问仍使用原文件码。
 * @apiSuccess {String} resultPayload.input.status 输入当前的会话状态。
 * @apiSuccess {Number/Null} resultPayload.input.width 输入宽度，单位：像素；探测完成前为 null。
 * @apiSuccess {Number/Null} resultPayload.input.height 输入高度，单位：像素；探测完成前为 null。
 * @apiSuccess {Number/Null} resultPayload.input.fps 输入帧率；探测完成前为 null。
 * @apiSuccess {Number} resultPayload.decodedFrames 解码送达会话的候选帧数，从会话创建起累计。
 * @apiSuccess {Number} resultPayload.droppedFrames 跳过的候选帧数，从会话创建起累计。
 * @apiSuccess {Number} resultPayload.inferredFrames 成功完成推理的帧数，从会话创建起累计。
 * @apiSuccess {Number} resultPayload.matchedFrames 检测命中的帧数，从会话创建起累计。
 * @apiSuccess {Number} resultPayload.postedFrames 成功推送回调的帧数，从会话创建起累计。
 * @apiSuccess {Number} resultPayload.droppedCallbacks 丢弃的回调数量，返回值为 0。跳过的画面数量见 droppedFrames，回调失败数量见 callbackFailures。
 * @apiSuccess {Number} resultPayload.callbackFailures 投递最终失败的回调数，从会话创建起累计。
 * @apiSuccess {Number} resultPayload.inferenceFailures 单帧推理失败数，从会话创建起累计。
 * @apiSuccess {String} resultPayload.streamId 后续查询和停止使用的会话标识。
 * @apiSuccess {String="starting","running","reconnecting","stopping","stopped","failed"} resultPayload.status 会话状态；stopped、failed 表示已结束；收到 stopping 时应继续查询，直至结束。
 * @apiSuccess {String} response 本次操作的文字说明，可能为空。
 * @apiSuccess {String} thought 补充说明，可能为空。
 * @apiSuccess {Object} performance 本次启动、查询或停止请求的用量与耗时；不代表整个视频的累计用量。
 * @apiSuccess {Number} performance.inputTokens 实际输入词元数；0 是合法值。
 * @apiSuccess {Number} performance.outputTokens 实际输出词元数；0 是合法值。
 * @apiSuccess {String} performance.elapsed 耗时的十进制字符串，单位：毫秒。
 * @apiSuccess {Number} sn 本次操作的请求编号。
 * @apiSuccess {String} unit SpecializedDetection。
 * @apiSuccess {Number} timestamp 本次操作结果的 Unix 毫秒时间戳。
 * @apiError {Object} error 错误详情。包含 state、code、reason 和 message。
 * @apiError {Number} error.state HTTP 状态码，与本次 HTTP 响应状态一致。
 * @apiError {Number} error.code 业务状态码，例如 1 参数错误、7 忙碌、31 检测失败或超时。
 * @apiError {String} error.reason 稳定的错误原因标识，如 UNIT_REJECTED、REQUEST_TOO_LARGE、DETECTION_TIMEOUT。
 * @apiError {String} error.message 供排查问题的错误说明文本。
 * @apiErrorExample {json} 启动请求超时:（HTTP 504）
 *     {"error":{"state":504,"code":31,"reason":"DETECTION_TIMEOUT","message":"Detection request timed out; remote execution may still be running"}}
 *
 * @apiErrorExample {json} 服务暂不可用（HTTP 503）
 *     {"error":{"state":503,"code":30,"reason":"UNIT_REJECTED","message":"Specialized detection failed (code 30)"}}
 *
 * @apiExample {javascript} 在回调接收程序中读取 PNG 元数据（Node.js）
 *     const fs = require('fs');
 *
 *     // pngBuffer 为回调 POST 请求的原始二进制请求体，vlm_meta 为 PNG 文本块。
 *     function readDetection(pngBuffer) {
 *         const marker = Buffer.from('vlm_meta');
 *         const start = pngBuffer.indexOf(marker) + marker.length;
 *         const chunkType = pngBuffer.subarray(start + 1, start + 4).toString();
 *         if (chunkType !== 'tEXt') throw new Error('vlm_meta text chunk not found');
 *         const valueEnd = pngBuffer.indexOf(0, start + 4);
 *         const metadata = JSON.parse(pngBuffer.subarray(start + 4, valueEnd).toString());
 *         const eventId = metadata.eventId; // 与 X-VLM-Event-Id 对应，用于去重
 *         const streamId = metadata.streamId;
 *         for (const region of metadata.resultPayload.refs) {
 *             for (const box of region.boxes) {
 *                 console.log(streamId, region.content, box.confidence, box);
 *             }
 *         }
 *         return eventId;
 *     }
 *
 * @apiSuccessExample {json} 启动成功：保存 streamId 后继续查询状态（HTTP 200）
 *     {
 *         "sn": 123456789,
 *         "unit": "SpecializedDetection",
 *         "timestamp": 1793322000000,
 *         "response": "",
 *         "thought": "",
 *         "resultPayload": {
 *             "streamId": "stream-001",
 *             "status": "starting",
 *             "profile": "fire-smoke",
 *             "sourceType": "video",
 *             "startedAt": 1793322000000,
 *             "stoppedAt": null,
 *             "stopReason": null,
 *             "lastError": null,
 *             "lastDataAt": null,
 *             "durationSeconds": null,
 *             "positionSeconds": 0,
 *             "progress": null,
 *             "inferenceFps": 2,
 *             "idleTimeoutSeconds": null,
 *             "intervalSeconds": 5,
 *             "parameters": {
 *                 "confidence": 0.4,
 *                 "sliced": false,
 *                 "classes": null
 *             },
 *             "input": {
 *                 "url": "<输入视频的描述地址>",
 *                 "status": "starting",
 *                 "width": null,
 *                 "height": null,
 *                 "fps": null
 *             },
 *             "decodedFrames": 0,
 *             "droppedFrames": 0,
 *             "inferredFrames": 0,
 *             "matchedFrames": 0,
 *             "postedFrames": 0,
 *             "droppedCallbacks": 0,
 *             "callbackFailures": 0,
 *             "inferenceFailures": 0
 *         },
 *         "performance": {
 *             "inputTokens": 0,
 *             "outputTokens": 0,
 *             "elapsed": "12"
 *         }
 *     }
 *
 * @apiSuccessExample {json} 查询视频进度：已处理 25%，成功推送四张命中图片（HTTP 200）
 *     {
 *         "sn": 123456819,
 *         "unit": "SpecializedDetection",
 *         "timestamp": 1793322030000,
 *         "response": "",
 *         "thought": "",
 *         "resultPayload": {
 *             "streamId": "stream-001",
 *             "status": "running",
 *             "profile": "fire-smoke",
 *             "sourceType": "video",
 *             "startedAt": 1793322000000,
 *             "stoppedAt": null,
 *             "stopReason": null,
 *             "lastError": null,
 *             "lastDataAt": 1793322030000,
 *             "durationSeconds": 120,
 *             "positionSeconds": 30,
 *             "progress": 0.25,
 *             "inferenceFps": 2,
 *             "intervalSeconds": 5,
 *             "input": {
 *                 "url": "<输入视频的描述地址>",
 *                 "status": "running",
 *                 "width": 1920,
 *                 "height": 1080,
 *                 "fps": 25
 *             },
 *             "decodedFrames": 61,
 *             "droppedFrames": 55,
 *             "inferredFrames": 6,
 *             "matchedFrames": 4,
 *             "postedFrames": 4,
 *             "droppedCallbacks": 0,
 *             "callbackFailures": 0,
 *             "inferenceFailures": 0
 *         },
 *         "performance": {
 *             "inputTokens": 0,
 *             "outputTokens": 0,
 *             "elapsed": "12"
 *         }
 *     }
 *
 * @apiSuccessExample {json} 停止完成：status 为 stopped 时结束轮询（HTTP 200）
 *     {
 *         "sn": 123456820,
 *         "unit": "SpecializedDetection",
 *         "timestamp": 1793322031000,
 *         "response": "",
 *         "thought": "",
 *         "resultPayload": {
 *             "streamId": "stream-001",
 *             "status": "stopped",
 *             "profile": "fire-smoke",
 *             "sourceType": "video",
 *             "startedAt": 1793322000000,
 *             "stoppedAt": 1793322031000,
 *             "stopReason": "requested",
 *             "lastError": null,
 *             "lastDataAt": 1793322030000,
 *             "durationSeconds": 120,
 *             "positionSeconds": 30,
 *             "progress": 0.25,
 *             "inferenceFps": 2,
 *             "intervalSeconds": 5,
 *             "input": {
 *                 "url": "<输入视频的描述地址>",
 *                 "status": "stopped",
 *                 "width": 1920,
 *                 "height": 1080,
 *                 "fps": 25
 *             },
 *             "decodedFrames": 61,
 *             "droppedFrames": 55,
 *             "inferredFrames": 6,
 *             "matchedFrames": 4,
 *             "postedFrames": 4,
 *             "droppedCallbacks": 0,
 *             "callbackFailures": 0,
 *             "inferenceFailures": 0
 *         },
 *         "performance": {
 *             "inputTokens": 0,
 *             "outputTokens": 0,
 *             "elapsed": "12"
 *         }
 *     }
 *
 * @apiSuccessExample {http} 命中回调请求（发送至 callbackUrl，并非本接口的响应）
 *     POST https://receiver.example.com/detection
 *     Content-Type: image/png
 *     X-VLM-Event-Id: stream-001:60
 *
 *     <带检测框和 vlm_meta 文本信息的 PNG 二进制数据>
 *
 * @apiSuccess (回调 PNG 元数据) {String} eventId 与 X-VLM-Event-Id 相同，接收方可用它去重。
 * @apiSuccess (回调 PNG 元数据) {String} streamId 命中图片所属的会话 ID。
 * @apiSuccess (回调 PNG 元数据) {String} unit 此处为 SpecializedDetection。
 * @apiSuccess (回调 PNG 元数据) {String} profile 回调使用的检测方案。
 * @apiSuccess (回调 PNG 元数据) {Number} sequence 本次命中的输入帧序号。
 * @apiSuccess (回调 PNG 元数据) {Number} timestamp 命中图片的 Unix 毫秒时间戳。
 * @apiSuccess (回调 PNG 元数据) {Number} [offsetSeconds] 命中画面在视频文件中的位置，单位为秒。实时流可能无此字段。
 * @apiSuccess (回调 PNG 元数据) {Object} resultPayload 命中图的检测结果，按专项图片检测的结果字段读取尺寸和目标框。
 *
 * @apiSuccessExample {json} 回调 PNG 的 vlm_meta 内容示例（从图片中解析得到）
 *     {
 *         "eventId": "stream-001:60",
 *         "streamId": "stream-001",
 *         "unit": "SpecializedDetection",
 *         "profile": "fire-smoke",
 *         "sequence": 60,
 *         "timestamp": 1793322030000,
 *         "offsetSeconds": 30,
 *         "resultPayload": {
 *             "profile": "fire-smoke",
 *             "width": 1920,
 *             "height": 1080,
 *             "refs": [
 *                 {
 *                     "content": "fire",
 *                     "classId": 0,
 *                     "boxes": [
 *                         {
 *                             "x1": 120,
 *                             "y1": 380,
 *                             "x2": 310,
 *                             "y2": 620,
 *                             "confidence": 0.93
 *                         }
 *                     ],
 *                     "points": []
 *                 }
 *             ]
 *         },
 *         "response": "",
 *         "performance": {
 *             "inputTokens": 0,
 *             "outputTokens": 0,
 *             "elapsed": "40"
 *         }
 *     }
 * @apiError 400 参数或检测方案不可用。检查字段、取值范围及 profile，确认所选方案已开通。
 * @apiError 401 认证失败。检查令牌有效期及设备、平台请求头。
 * @apiError 403 无权访问频道或文件。使用当前用户和域所属的资源。
 * @apiError 404 资源不存在。确认文件已上传完成，或核对视频会话的 streamId。
 * @apiError 413 请求体过大。JSON 请求体须在 64 KiB 内，媒体通过文件接口上传。
 * @apiError 422 媒体无法处理。检查上传文件是否完整、格式是否可用，或视频源能否访问。
 * @apiError 429 服务繁忙。降低并发并延迟重试。
 * @apiError 502 检测失败。可稍后重试，持续失败时提供错误码并联系服务提供方。
 * @apiError 503 服务暂不可用。稍后重试或联系服务提供方。
 * @apiError 504 请求超时。视频启动超时后可能仍在运行，避免立即重复创建会话。

 */
