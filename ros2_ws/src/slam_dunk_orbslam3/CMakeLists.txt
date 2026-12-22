cmake_minimum_required(VERSION 3.8)
project(slam_dunk_orbslam3)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(CMAKE_COMPILER_IS_GNUCXX OR CMAKE_CXX_COMPILER_ID MATCHES "Clang")
  add_compile_options(-Wall -Wextra -Wpedantic)
endif()

find_package(ament_cmake REQUIRED)
find_package(ament_cmake_python REQUIRED)
find_package(rclcpp REQUIRED)
find_package(std_msgs REQUIRED)
find_package(sensor_msgs REQUIRED)
find_package(geometry_msgs REQUIRED)
find_package(nav_msgs REQUIRED)
find_package(tf2_ros REQUIRED)
find_package(cv_bridge REQUIRED)
find_package(slam_dunk_msgs REQUIRED)
find_package(OpenCV REQUIRED)
find_package(Eigen3 REQUIRED)

set(ORBSLAM3_ROOT "/opt/orbslam3" CACHE PATH "Prefix where headless ORB-SLAM3 is installed.")

add_executable(orbslam3_node src/orbslam3_node.cpp)
target_include_directories(orbslam3_node PRIVATE
  ${ORBSLAM3_ROOT}/include
  ${ORBSLAM3_ROOT}/include/CameraModels
  ${EIGEN3_INCLUDE_DIR}
  ${OpenCV_INCLUDE_DIRS}
)
ament_target_dependencies(orbslam3_node
  rclcpp
  std_msgs
  sensor_msgs
  geometry_msgs
  nav_msgs
  tf2_ros
  cv_bridge
  slam_dunk_msgs
)
target_link_libraries(orbslam3_node
  ${ORBSLAM3_ROOT}/lib/libORB_SLAM3.so
  ${ORBSLAM3_ROOT}/lib/libDBoW2.so
  ${ORBSLAM3_ROOT}/lib/libg2o.so
  ${OpenCV_LIBS}
  crypto
  pthread
)

install(TARGETS orbslam3_node
  DESTINATION lib/${PROJECT_NAME}
)

ament_python_install_package(${PROJECT_NAME})

install(DIRECTORY launch
  DESTINATION share/${PROJECT_NAME}
)

ament_package()
