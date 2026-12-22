// ROS 2 wrapper for headless ORB-SLAM3 implementing docs/backend-interface.md.

#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <deque>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <sys/types.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include <cv_bridge/cv_bridge.h>
#include <geometry_msgs/msg/pose_stamped.hpp>
#include <geometry_msgs/msg/transform_stamped.hpp>
#include <nav_msgs/msg/path.hpp>
#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <rclcpp/rclcpp.hpp>
#include <sensor_msgs/msg/image.hpp>
#include <sensor_msgs/msg/imu.hpp>
#include <sensor_msgs/msg/point_cloud2.hpp>
#include <sensor_msgs/msg/point_field.hpp>
#include <std_msgs/msg/string.hpp>
#include <tf2_ros/transform_broadcaster.h>
#include <slam_dunk_msgs/msg/features.hpp>

#include "ImuTypes.h"
#include "MapPoint.h"
#include "System.h"
#include "Tracking.h"

namespace fs = std::filesystem;
using SteadyClock = std::chrono::steady_clock;

namespace {

constexpr double kIdleSeconds = 3.0;
constexpr double kMaxDrainSeconds = 120.0;
constexpr double kPathPeriodSeconds = 0.5;
constexpr double kImuFlushGraceSeconds = 0.5;
constexpr double kShutdownTimeoutSeconds = 5.0;

inline int64_t stamp_to_ns(const builtin_interfaces::msg::Time& s) {
  return static_cast<int64_t>(s.sec) * 1000000000LL + static_cast<int64_t>(s.nanosec);
}

inline double stamp_to_sec(const builtin_interfaces::msg::Time& s) {
  return static_cast<double>(s.sec) + static_cast<double>(s.nanosec) * 1e-9;
}

inline bool is_finite_vec3(const Eigen::Vector3f& v) {
  return std::isfinite(v.x()) && std::isfinite(v.y()) && std::isfinite(v.z());
}

inline bool is_finite_quat(const Eigen::Quaternionf& q) {
  return std::isfinite(q.x()) && std::isfinite(q.y()) &&
         std::isfinite(q.z()) && std::isfinite(q.w());
}

std::string json_escape(const std::string& input) {
  std::ostringstream oss;
  for (unsigned char c : input) {
    switch (c) {
      case '"':  oss << "\\\""; break;
      case '\\': oss << "\\\\"; break;
      case '\b': oss << "\\b";  break;
      case '\f': oss << "\\f";  break;
      case '\n': oss << "\\n";  break;
      case '\r': oss << "\\r";  break;
      case '\t': oss << "\\t";  break;
      default:
        if (c < 0x20) {
          oss << "\\u" << std::hex << std::setw(4) << std::setfill('0') << static_cast<int>(c)
              << std::dec;
        } else {
          oss << static_cast<char>(c);
        }
    }
  }
  return oss.str();
}

int run_config_gen(
    const fs::path& recording_yaml,
    int width,
    int height,
    const fs::path& out_dir,
    const std::string& mode,
    double fps) {
  const std::string w_str = std::to_string(width);
  const std::string h_str = std::to_string(height);
  const std::string fps_str = std::to_string(fps);
  const std::string rec_str = recording_yaml.string();
  const std::string out_str = out_dir.string();

  std::vector<const char*> args = {
      "python3",
      "-m", "slam_dunk_orbslam3.config_gen",
      rec_str.c_str(),
      "--width", w_str.c_str(),
      "--height", h_str.c_str(),
      "--out-dir", out_str.c_str(),
      "--mode", mode.c_str(),
      "--fps", fps_str.c_str(),
      nullptr,
  };

  pid_t pid = fork();
  if (pid < 0) {
    return -1;
  }
  if (pid == 0) {
    execvp("python3", const_cast<char* const*>(args.data()));
    _exit(127);
  }
  int status = 0;
  while (waitpid(pid, &status, 0) < 0) {
    if (errno != EINTR) {
      return -1;
    }
  }
  if (WIFEXITED(status)) {
    return WEXITSTATUS(status);
  }
  return -1;
}

struct CameraMeta {
  bool use_imu = false;
  double time_offset_s = 0.0;
  bool is_pinhole = true;
  double fx = 0.0;
  double fy = 0.0;
  double cx = 0.0;
  double cy = 0.0;
  double k1 = 0.0;
  double k2 = 0.0;
  double p1 = 0.0;
  double p2 = 0.0;
  double k3 = 0.0;
  bool has_distortion = false;
  std::vector<std::string> warnings;
};

bool load_meta_yaml(const fs::path& path, CameraMeta& meta) {
  cv::FileStorage fs_meta(path.string(), cv::FileStorage::READ);
  if (!fs_meta.isOpened()) {
    return false;
  }
  int use_imu_i = 0;
  int is_pinhole_i = 1;
  fs_meta["use_imu"] >> use_imu_i;
  fs_meta["time_offset_s"] >> meta.time_offset_s;
  fs_meta["is_pinhole"] >> is_pinhole_i;
  fs_meta["fx"] >> meta.fx;
  fs_meta["fy"] >> meta.fy;
  fs_meta["cx"] >> meta.cx;
  fs_meta["cy"] >> meta.cy;
  fs_meta["k1"] >> meta.k1;
  fs_meta["k2"] >> meta.k2;
  fs_meta["p1"] >> meta.p1;
  fs_meta["p2"] >> meta.p2;
  fs_meta["k3"] >> meta.k3;
  meta.use_imu = (use_imu_i != 0);
  meta.is_pinhole = (is_pinhole_i != 0);
  meta.has_distortion = meta.is_pinhole &&
      (meta.k1 != 0.0 || meta.k2 != 0.0 || meta.p1 != 0.0 || meta.p2 != 0.0 || meta.k3 != 0.0);

  cv::FileNode wnode = fs_meta["warnings"];
  if (!wnode.empty() && wnode.isSeq()) {
    for (const auto& item : wnode) {
      std::string w;
      item >> w;
      if (!w.empty()) {
        meta.warnings.push_back(w);
      }
    }
  }
  return true;
}

cv::Point2f redistort_pinhole(const cv::Point2f& pt, const CameraMeta& m) {
  if (!m.has_distortion || m.fx == 0.0 || m.fy == 0.0) {
    return pt;
  }
  const double x = (static_cast<double>(pt.x) - m.cx) / m.fx;
  const double y = (static_cast<double>(pt.y) - m.cy) / m.fy;
  const double r2 = x * x + y * y;
  const double radial = 1.0 + m.k1 * r2 + m.k2 * r2 * r2 + m.k3 * r2 * r2 * r2;
  const double xd = x * radial + 2.0 * m.p1 * x * y + m.p2 * (r2 + 2.0 * x * x);
  const double yd = y * radial + m.p1 * (r2 + 2.0 * y * y) + 2.0 * m.p2 * x * y;
  return cv::Point2f(
      static_cast<float>(m.fx * xd + m.cx),
      static_cast<float>(m.fy * yd + m.cy));
}

}  // namespace

class OrbSlam3Node : public rclcpp::Node {
public:
  OrbSlam3Node() : Node("slam_dunk_orbslam3_wrapper") {
    voc_file_ = declare_parameter<std::string>("voc_file", "/opt/orbslam3/Vocabulary/ORBvoc.txt");
    config_dir_ = declare_parameter<std::string>("config_dir", "/tmp/slam_dunk_orbslam3_cfg");
    mode_ = declare_parameter<std::string>("mode", "auto");
    exit_when_done_ = declare_parameter<bool>("exit_when_done", false);
    result_file_ = declare_parameter<std::string>("result_file", "");

    pose_pub_ = create_publisher<geometry_msgs::msg::PoseStamped>("/slam/pose", 50);
    features_pub_ = create_publisher<slam_dunk_msgs::msg::Features>("/slam/features", 50);
    landmarks_pub_ = create_publisher<sensor_msgs::msg::PointCloud2>("/slam/landmarks", 50);
    path_pub_ = create_publisher<nav_msgs::msg::Path>("/slam/path", 10);
    tf_broadcaster_ = std::make_unique<tf2_ros::TransformBroadcaster>(*this);
    path_.header.frame_id = "world";

    last_output_ns_ = SteadyClock::now().time_since_epoch().count();

    rclcpp::QoS info_qos(1);
    info_qos.reliable().transient_local();
    info_sub_ = create_subscription<std_msgs::msg::String>(
        "/recording/info", info_qos,
        std::bind(&OrbSlam3Node::on_info, this, std::placeholders::_1));

    rclcpp::QoS img_qos(500);
    img_qos.reliable();
    img_sub_ = create_subscription<sensor_msgs::msg::Image>(
        "/camera/image_raw", img_qos,
        std::bind(&OrbSlam3Node::on_image, this, std::placeholders::_1));

    if (exit_when_done_) {
      done_timer_ = create_wall_timer(
          std::chrono::milliseconds(500),
          std::bind(&OrbSlam3Node::check_done, this));
    }

    worker_ = std::thread(&OrbSlam3Node::worker_loop, this);
    RCLCPP_INFO(
        get_logger(),
        "ORB-SLAM3 wrapper ready (mode=%s); waiting for /recording/info and /camera/image_raw...",
        mode_.c_str());
  }

  ~OrbSlam3Node() override {
    stop_worker();
    shutdown_slam_bounded();
  }

  int exit_code() const { return exit_code_.load(); }

private:
  void on_info(const std_msgs::msg::String::SharedPtr msg) {
    std::lock_guard<std::mutex> lock(mu_);
    if (!recording_yaml_.empty()) {
      return;
    }
    recording_yaml_ = msg->data;
    RCLCPP_INFO(get_logger(), "Received /recording/info.");
    cv_.notify_all();
  }

  void on_image(const sensor_msgs::msg::Image::SharedPtr msg) {
    std::lock_guard<std::mutex> lock(mu_);
    if (img_width_ == 0 || img_height_ == 0) {
      img_width_ = static_cast<int>(msg->width);
      img_height_ = static_cast<int>(msg->height);
      RCLCPP_INFO(
          get_logger(),
          "Detected image resolution: %dx%d (%s).",
          img_width_, img_height_, msg->encoding.c_str());
    }
    if (!accept_images_) {
      cv_.notify_all();
      return;
    }
    const int64_t stamp_ns = stamp_to_ns(msg->header.stamp);
    if (stamp_ns == last_enqueued_img_ns_) {
      // Deduplicate slam_dunk_player's priming frame when playback restarts from frame 0.
      return;
    }
    last_enqueued_img_ns_ = stamp_ns;
    img_buf_.push_back(msg);
    cv_.notify_all();
  }

  void on_imu(const sensor_msgs::msg::Imu::SharedPtr msg) {
    std::lock_guard<std::mutex> lock(mu_);
    imu_buf_.push_back(msg);
    cv_.notify_all();
  }

  void subscribe_imu() {
    rclcpp::QoS imu_qos(4000);
    imu_qos.reliable();
    imu_sub_ = create_subscription<sensor_msgs::msg::Imu>(
        "/imu/data_raw", imu_qos,
        std::bind(&OrbSlam3Node::on_imu, this, std::placeholders::_1));
  }

  void check_done() {
    if (stopping_.load()) {
      return;
    }
    const auto now = SteadyClock::now();
    const size_t pubs = count_publishers("/camera/image_raw");
    if (pubs > 0) {
      input_seen_.store(true);
      return;
    }
    if (!input_seen_.load()) {
      return;
    }
    bool buf_empty = false;
    {
      std::lock_guard<std::mutex> lock(mu_);
      if (!input_ended_) {
        input_ended_ = true;
        input_end_time_ = now;
        RCLCPP_INFO(get_logger(), "Input ended; waiting for ORB-SLAM3 to finish...");
        cv_.notify_all();
      }
      buf_empty = img_buf_.empty();
    }

    const double since_end = std::chrono::duration<double>(now - input_end_time_).count();
    const double since_out =
        static_cast<double>(now.time_since_epoch().count() - last_output_ns_.load()) * 1e-9;

    if (buf_empty && !processing_frame_.load() &&
        since_end >= kIdleSeconds && since_out >= kIdleSeconds) {
      const int64_t poses = pose_count_.load();
      if (poses == 0) {
        finish(1, "ORB-SLAM3 never initialized, so there are no poses.");
      } else {
        finish(0, "ORB-SLAM3 processed the whole recording (" + std::to_string(poses) + " poses).");
      }
      return;
    }
    if (since_end >= kMaxDrainSeconds) {
      finish(
          1,
          "ORB-SLAM3 was still busy " + std::to_string(static_cast<int>(kMaxDrainSeconds)) +
              " s after the recording ended, so its output is incomplete. Try a lower playback rate.");
    }
  }

  void write_result(bool ok, const std::string& message) {
    if (result_file_.empty()) {
      return;
    }
    bool expected = false;
    if (!result_written_.compare_exchange_strong(expected, true)) {
      return;
    }
    try {
      const fs::path p(result_file_);
      if (p.has_parent_path()) {
        fs::create_directories(p.parent_path());
      }
      std::ofstream out(p);
      out << "{\n"
          << "  \"ok\": " << (ok ? "true" : "false") << ",\n"
          << "  \"message\": \"" << json_escape(message) << "\",\n"
          << "  \"poses\": " << pose_count_.load() << "\n"
          << "}\n";
    } catch (const std::exception& e) {
      RCLCPP_ERROR(get_logger(), "Failed to write result.json: %s", e.what());
    }
  }

  void finish(int code, const std::string& message) {
    bool expected = false;
    if (!stopping_.compare_exchange_strong(expected, true)) {
      return;
    }
    exit_code_.store(code);
    if (code == 0) {
      RCLCPP_INFO(get_logger(), "%s", message.c_str());
    } else {
      RCLCPP_ERROR(get_logger(), "%s", message.c_str());
    }
    write_result(code == 0, message);
    cv_.notify_all();
    rclcpp::shutdown();
  }

  void worker_loop() {
    // 1. Wait for /recording/info and first image dimensions.
    std::string yaml_text;
    int width = 0;
    int height = 0;
    {
      std::unique_lock<std::mutex> lock(mu_);
      cv_.wait(lock, [&]() {
        return stopping_.load() || (!recording_yaml_.empty() && img_width_ > 0 && img_height_ > 0);
      });
      if (stopping_.load()) {
        return;
      }
      yaml_text = recording_yaml_;
      width = img_width_;
      height = img_height_;
    }

    // 2. Write recording.yaml and generate ORB-SLAM3 settings.
    const fs::path cfg_dir(config_dir_);
    std::error_code ec;
    fs::create_directories(cfg_dir, ec);
    if (ec) {
      finish(1, "Failed to create config directory: " + cfg_dir.string());
      return;
    }
    const fs::path rec_path = cfg_dir / "recording.yaml";
    {
      std::ofstream out(rec_path);
      out << yaml_text;
    }
    const int gen_rc = run_config_gen(rec_path, width, height, cfg_dir, mode_, 30.0);
    if (gen_rc != 0) {
      finish(1, "ORB-SLAM3 config generation failed (exit code " + std::to_string(gen_rc) + ").");
      return;
    }
    const fs::path settings_path = cfg_dir / "orbslam3_settings.yaml";
    const fs::path meta_path = cfg_dir / "config_meta.yaml";
    if (!load_meta_yaml(meta_path, meta_)) {
      finish(1, "Failed to read generated ORB-SLAM3 config metadata.");
      return;
    }
    for (const auto& w : meta_.warnings) {
      RCLCPP_WARN(get_logger(), "%s", w.c_str());
    }

    if (!fs::is_regular_file(voc_file_)) {
      finish(1, "ORB-SLAM3 vocabulary file not found: " + voc_file_);
      return;
    }

    // 3. In monocular mode, start buffering frames BEFORE loading ORBvoc.txt so
    //    nothing is dropped when slam_dunk_player begins playback.
    if (!meta_.use_imu) {
      std::lock_guard<std::mutex> lock(mu_);
      accept_images_ = true;
    }

    const auto sensor =
        meta_.use_imu ? ORB_SLAM3::System::IMU_MONOCULAR : ORB_SLAM3::System::MONOCULAR;
    RCLCPP_INFO(
        get_logger(),
        "Loading ORB-SLAM3 (%s) with settings=%s voc=%s...",
        meta_.use_imu ? "IMU_MONOCULAR" : "MONOCULAR",
        settings_path.c_str(),
        voc_file_.c_str());

    try {
      std::lock_guard<std::mutex> slock(slam_mu_);
      slam_ = std::make_unique<ORB_SLAM3::System>(
          voc_file_, settings_path.string(), sensor, false);
    } catch (const std::exception& e) {
      finish(1, std::string("ORB-SLAM3 failed to initialize: ") + e.what());
      return;
    }

    // 4. In IMU-monocular mode, discard the priming frame and subscribe to IMU now;
    //    slam_dunk_player will wait for this subscription before starting playback.
    if (meta_.use_imu) {
      {
        std::lock_guard<std::mutex> lock(mu_);
        img_buf_.clear();
        imu_buf_.clear();
        last_enqueued_img_ns_ = -1;
        accept_images_ = true;
      }
      subscribe_imu();
      RCLCPP_INFO(get_logger(), "Subscribed to /imu/data_raw; waiting for synchronized stream...");
    } else {
      RCLCPP_INFO(get_logger(), "ORB-SLAM3 monocular ready; processing buffered frames...");
    }

    // 5. Main tracking loop.
    bool have_first_frame = false;
    double last_imu_t = -1e18;
    int64_t last_pose_ns = -1;
    auto last_path_pub = SteadyClock::now() - std::chrono::seconds(10);

    while (!stopping_.load() && rclcpp::ok()) {
      sensor_msgs::msg::Image::SharedPtr img_msg;
      std::vector<ORB_SLAM3::IMU::Point> imu_meas;
      double t_img = 0.0;

      {
        std::unique_lock<std::mutex> lock(mu_);
        cv_.wait_for(lock, std::chrono::milliseconds(100), [&]() {
          if (stopping_.load()) {
            return true;
          }
          if (img_buf_.empty()) {
            return false;
          }
          if (!meta_.use_imu) {
            return true;
          }
          const double next_t = stamp_to_sec(img_buf_.front()->header.stamp) + meta_.time_offset_s;
          if (!imu_buf_.empty() && stamp_to_sec(imu_buf_.back()->header.stamp) >= next_t) {
            return true;
          }
          if (input_ended_) {
            const double since_end =
                std::chrono::duration<double>(SteadyClock::now() - input_end_time_).count();
            return since_end >= kImuFlushGraceSeconds;
          }
          return false;
        });

        if (stopping_.load()) {
          break;
        }
        if (img_buf_.empty()) {
          continue;
        }
        const double next_t = stamp_to_sec(img_buf_.front()->header.stamp) + meta_.time_offset_s;
        if (meta_.use_imu) {
          const bool imu_ready =
              !imu_buf_.empty() && stamp_to_sec(imu_buf_.back()->header.stamp) >= next_t;
          const bool flush = input_ended_ &&
              std::chrono::duration<double>(SteadyClock::now() - input_end_time_).count() >=
                  kImuFlushGraceSeconds;
          if (!imu_ready && !flush) {
            continue;
          }
        }

        img_msg = img_buf_.front();
        img_buf_.pop_front();
        t_img = next_t;

        if (meta_.use_imu) {
          while (!imu_buf_.empty() && stamp_to_sec(imu_buf_.front()->header.stamp) <= t_img) {
            const auto& m = imu_buf_.front();
            const double t_imu = stamp_to_sec(m->header.stamp);
            if (t_imu > last_imu_t) {
              imu_meas.emplace_back(
                  static_cast<float>(m->linear_acceleration.x),
                  static_cast<float>(m->linear_acceleration.y),
                  static_cast<float>(m->linear_acceleration.z),
                  static_cast<float>(m->angular_velocity.x),
                  static_cast<float>(m->angular_velocity.y),
                  static_cast<float>(m->angular_velocity.z),
                  t_imu);
              last_imu_t = t_imu;
            }
            imu_buf_.pop_front();
          }
        }
      }

      if (meta_.use_imu && have_first_frame && imu_meas.empty()) {
        // ORB-SLAM3 requires at least one IMU measurement between consecutive frames.
        continue;
      }

      cv::Mat gray;
      try {
        cv_bridge::CvImageConstPtr cv_ptr = cv_bridge::toCvShare(img_msg);
        if (cv_ptr->encoding == "mono8") {
          gray = cv_ptr->image;
        } else if (cv_ptr->encoding == "bgr8") {
          cv::cvtColor(cv_ptr->image, gray, cv::COLOR_BGR2GRAY);
        } else if (cv_ptr->encoding == "rgb8") {
          cv::cvtColor(cv_ptr->image, gray, cv::COLOR_RGB2GRAY);
        } else {
          gray = cv_bridge::toCvCopy(img_msg, "mono8")->image;
        }
      } catch (const cv_bridge::Exception& e) {
        RCLCPP_WARN(get_logger(), "Skipping frame (cv_bridge error): %s", e.what());
        continue;
      }

      processing_frame_.store(true);
      Sophus::SE3f Tcw;
      int state = ORB_SLAM3::Tracking::NOT_INITIALIZED;
      std::vector<ORB_SLAM3::MapPoint*> map_points;
      std::vector<cv::KeyPoint> keypoints_un;
      {
        std::lock_guard<std::mutex> slock(slam_mu_);
        if (!slam_) {
          processing_frame_.store(false);
          break;
        }
        if (meta_.use_imu) {
          Tcw = slam_->TrackMonocular(gray, t_img, imu_meas);
        } else {
          Tcw = slam_->TrackMonocular(gray, t_img);
        }
        have_first_frame = true;
        state = slam_->GetTrackingState();
        map_points = slam_->GetTrackedMapPoints();
        keypoints_un = slam_->GetTrackedKeyPointsUn();
      }
      processing_frame_.store(false);
      last_output_ns_.store(SteadyClock::now().time_since_epoch().count());

      const int64_t orig_ns = stamp_to_ns(img_msg->header.stamp);
      const bool tracking_ok =
          (state == ORB_SLAM3::Tracking::OK || state == ORB_SLAM3::Tracking::OK_KLT);

      if (tracking_ok && orig_ns > last_pose_ns) {
        const Sophus::SE3f Twc = Tcw.inverse();
        const Eigen::Vector3f t = Twc.translation();
        const Eigen::Quaternionf q = Twc.unit_quaternion();
        if (is_finite_vec3(t) && is_finite_quat(q)) {
          last_pose_ns = orig_ns;
          pose_count_.fetch_add(1);

          geometry_msgs::msg::PoseStamped pose_msg;
          pose_msg.header.stamp = img_msg->header.stamp;
          pose_msg.header.frame_id = "world";
          pose_msg.pose.position.x = static_cast<double>(t.x());
          pose_msg.pose.position.y = static_cast<double>(t.y());
          pose_msg.pose.position.z = static_cast<double>(t.z());
          pose_msg.pose.orientation.x = static_cast<double>(q.x());
          pose_msg.pose.orientation.y = static_cast<double>(q.y());
          pose_msg.pose.orientation.z = static_cast<double>(q.z());
          pose_msg.pose.orientation.w = static_cast<double>(q.w());
          pose_pub_->publish(pose_msg);

          geometry_msgs::msg::TransformStamped tf_msg;
          tf_msg.header = pose_msg.header;
          tf_msg.child_frame_id = "camera";
          tf_msg.transform.translation.x = pose_msg.pose.position.x;
          tf_msg.transform.translation.y = pose_msg.pose.position.y;
          tf_msg.transform.translation.z = pose_msg.pose.position.z;
          tf_msg.transform.rotation = pose_msg.pose.orientation;
          tf_broadcaster_->sendTransform(tf_msg);

          path_.poses.push_back(pose_msg);
          const auto now = SteadyClock::now();
          if (std::chrono::duration<double>(now - last_path_pub).count() >= kPathPeriodSeconds) {
            last_path_pub = now;
            path_.header.stamp = pose_msg.header.stamp;
            path_pub_->publish(path_);
          }
        }
      }

      publish_features_and_landmarks(img_msg->header.stamp, map_points, keypoints_un);
    }
  }

  void publish_features_and_landmarks(
      const builtin_interfaces::msg::Time& stamp,
      const std::vector<ORB_SLAM3::MapPoint*>& map_points,
      const std::vector<cv::KeyPoint>& keypoints_un) {
    struct Landmark {
      float x, y, z;
      uint32_t id;
    };

    std::vector<uint32_t> ids;
    std::vector<float> us;
    std::vector<float> vs;
    std::vector<Landmark> landmarks;

    const size_t n = std::min(map_points.size(), keypoints_un.size());
    ids.reserve(n);
    us.reserve(n);
    vs.reserve(n);
    landmarks.reserve(n);

    for (size_t i = 0; i < n; ++i) {
      ORB_SLAM3::MapPoint* mp = map_points[i];
      if (!mp || mp->isBad()) {
        continue;
      }
      const Eigen::Vector3f pos = mp->GetWorldPos();
      if (!is_finite_vec3(pos)) {
        continue;
      }
      const cv::Point2f px = meta_.is_pinhole
          ? redistort_pinhole(keypoints_un[i].pt, meta_)
          : keypoints_un[i].pt;
      if (!std::isfinite(px.x) || !std::isfinite(px.y)) {
        continue;
      }
      const uint32_t id = static_cast<uint32_t>(mp->mnId);
      ids.push_back(id);
      us.push_back(px.x);
      vs.push_back(px.y);
      landmarks.push_back(Landmark{pos.x(), pos.y(), pos.z(), id});
    }

    slam_dunk_msgs::msg::Features feat_msg;
    feat_msg.header.stamp = stamp;
    feat_msg.header.frame_id = "camera";

    if (!landmarks.empty()) {
      feat_msg.ids = std::move(ids);
      feat_msg.u = std::move(us);
      feat_msg.v = std::move(vs);
      features_pub_->publish(feat_msg);

      sensor_msgs::msg::PointCloud2 cloud;
      cloud.header.stamp = stamp;
      cloud.header.frame_id = "world";
      cloud.height = 1;
      cloud.width = static_cast<uint32_t>(landmarks.size());
      cloud.is_bigendian = false;
      cloud.is_dense = true;
      cloud.point_step = 16;
      cloud.row_step = cloud.point_step * cloud.width;

      sensor_msgs::msg::PointField fx, fy, fz, fid;
      fx.name = "x";  fx.offset = 0;  fx.datatype = sensor_msgs::msg::PointField::FLOAT32; fx.count = 1;
      fy.name = "y";  fy.offset = 4;  fy.datatype = sensor_msgs::msg::PointField::FLOAT32; fy.count = 1;
      fz.name = "z";  fz.offset = 8;  fz.datatype = sensor_msgs::msg::PointField::FLOAT32; fz.count = 1;
      fid.name = "id"; fid.offset = 12; fid.datatype = sensor_msgs::msg::PointField::UINT32; fid.count = 1;
      cloud.fields = {fx, fy, fz, fid};

      cloud.data.resize(cloud.row_step);
      uint8_t* ptr = cloud.data.data();
      for (const auto& lm : landmarks) {
        std::memcpy(ptr + 0, &lm.x, 4);
        std::memcpy(ptr + 4, &lm.y, 4);
        std::memcpy(ptr + 8, &lm.z, 4);
        std::memcpy(ptr + 12, &lm.id, 4);
        ptr += 16;
      }
      landmarks_pub_->publish(cloud);
    } else if (!keypoints_un.empty()) {
      // Publish detected keypoints without ids before initialization (per docs/backend-interface.md).
      feat_msg.u.reserve(keypoints_un.size());
      feat_msg.v.reserve(keypoints_un.size());
      for (const auto& kp : keypoints_un) {
        const cv::Point2f px = meta_.is_pinhole ? redistort_pinhole(kp.pt, meta_) : kp.pt;
        if (std::isfinite(px.x) && std::isfinite(px.y)) {
          feat_msg.u.push_back(px.x);
          feat_msg.v.push_back(px.y);
        }
      }
      features_pub_->publish(feat_msg);
    }
  }

  void stop_worker() {
    stopping_.store(true);
    cv_.notify_all();
    if (worker_.joinable()) {
      worker_.join();
    }
  }

  void shutdown_slam_bounded() {
    std::unique_ptr<ORB_SLAM3::System> slam_to_close;
    {
      std::lock_guard<std::mutex> slock(slam_mu_);
      slam_to_close = std::move(slam_);
    }
    if (!slam_to_close) {
      return;
    }
    auto done = std::make_shared<std::atomic<bool>>(false);
    auto cv_s = std::make_shared<std::condition_variable>();
    auto mu_s = std::make_shared<std::mutex>();
    ORB_SLAM3::System* raw = slam_to_close.release();
    std::thread([raw, done, cv_s, mu_s]() {
      raw->Shutdown();
      delete raw;
      done->store(true);
      std::lock_guard<std::mutex> lock(*mu_s);
      cv_s->notify_all();
    }).detach();

    std::unique_lock<std::mutex> lock(*mu_s);
    if (!cv_s->wait_for(
            lock,
            std::chrono::milliseconds(static_cast<int>(kShutdownTimeoutSeconds * 1000)),
            [&]() { return done->load(); })) {
      RCLCPP_WARN(
          get_logger(),
          "ORB-SLAM3 Shutdown() exceeded %.0f s timeout; exiting anyway.",
          kShutdownTimeoutSeconds);
    }
  }

  std::string voc_file_;
  std::string config_dir_;
  std::string mode_;
  bool exit_when_done_ = false;
  std::string result_file_;

  CameraMeta meta_;
  std::mutex mu_;
  std::condition_variable cv_;
  std::string recording_yaml_;
  int img_width_ = 0;
  int img_height_ = 0;
  bool accept_images_ = false;
  bool input_ended_ = false;
  SteadyClock::time_point input_end_time_;
  int64_t last_enqueued_img_ns_ = -1;
  std::deque<sensor_msgs::msg::Image::SharedPtr> img_buf_;
  std::deque<sensor_msgs::msg::Imu::SharedPtr> imu_buf_;

  std::mutex slam_mu_;
  std::unique_ptr<ORB_SLAM3::System> slam_;

  std::atomic<bool> stopping_{false};
  std::atomic<bool> input_seen_{false};
  std::atomic<bool> processing_frame_{false};
  std::atomic<bool> result_written_{false};
  std::atomic<int64_t> last_output_ns_{0};
  std::atomic<int64_t> pose_count_{0};
  std::atomic<int> exit_code_{0};

  rclcpp::Publisher<geometry_msgs::msg::PoseStamped>::SharedPtr pose_pub_;
  rclcpp::Publisher<slam_dunk_msgs::msg::Features>::SharedPtr features_pub_;
  rclcpp::Publisher<sensor_msgs::msg::PointCloud2>::SharedPtr landmarks_pub_;
  rclcpp::Publisher<nav_msgs::msg::Path>::SharedPtr path_pub_;
  std::unique_ptr<tf2_ros::TransformBroadcaster> tf_broadcaster_;
  nav_msgs::msg::Path path_;

  rclcpp::Subscription<std_msgs::msg::String>::SharedPtr info_sub_;
  rclcpp::Subscription<sensor_msgs::msg::Image>::SharedPtr img_sub_;
  rclcpp::Subscription<sensor_msgs::msg::Imu>::SharedPtr imu_sub_;
  rclcpp::TimerBase::SharedPtr done_timer_;

  std::thread worker_;
};

int main(int argc, char** argv) {
  rclcpp::init(argc, argv);
  int code = 0;
  {
    auto node = std::make_shared<OrbSlam3Node>();
    rclcpp::spin(node);
    code = node->exit_code();
  }
  if (rclcpp::ok()) {
    rclcpp::shutdown();
  }
  return code;
}
